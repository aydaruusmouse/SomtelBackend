package com.sarif.auto

import android.content.Context
import android.provider.Settings
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class SecurePrefs(context: Context) {

    private val appContext = context.applicationContext

    // Building the Keystore master key + encrypted prefs costs ~100–400ms; the SMS → transfer path
    // creates SecurePrefs dozens of times on the main thread, so the store is built once per process.
    private val prefs = sharedStore(appContext)

    var pin: String
        get() {
            val raw = prefs.getString(KEY_PIN, DEFAULT_SERVICE_PIN) ?: DEFAULT_SERVICE_PIN
            return raw.ifBlank { DEFAULT_SERVICE_PIN }
        }
        set(v) = prefs.edit().putString(KEY_PIN, v).apply()

    var recipientMsisdn: String
        get() = prefs.getString(KEY_RECIPIENT, DEFAULT_RECIPIENT) ?: DEFAULT_RECIPIENT
        set(v) = prefs.edit().putString(KEY_RECIPIENT, v).apply()

    /** False while the recipient is still the "xxxxxxx" placeholder (or not a phone number). */
    val hasValidRecipient: Boolean
        get() = Regex("""^\+?\d{6,15}$""").matches(recipientMsisdn.trim())

    /** One USSD per line for balance. A single line like *222# is enough — service PIN is auto-sent as step 2. Use {PIN} on extra lines if needed. */
    var balanceUssdSteps: String
        get() = prefs.getString(
            KEY_BALANCE_STEPS,
            DEFAULT_BALANCE_STEPS
        ) ?: DEFAULT_BALANCE_STEPS
        set(v) = prefs.edit().putString(KEY_BALANCE_STEPS, v).apply()

    /**
     * One USSD per line after a positive balance is detected.
     * Placeholders: {RECIPIENT}, {AMOUNT}, {PIN}, {BANK_PIN} (see [transferBankPinPlain]).
     * [resolveTransferAmountForSend] picks `{AMOUNT}`: non-empty [sendTransferAmountPlain], else
     * [balanceJustParsed] / [lastParsedBalancePlain]. No silent fallback to 500.
     */
    var sendMoneySteps: String
        get() = prefs.getString(
            KEY_SEND_STEPS,
            DEFAULT_SEND_STEPS
        ) ?: DEFAULT_SEND_STEPS
        set(v) = prefs.edit().putString(KEY_SEND_STEPS, v).apply()

    /** Digits substituted for `{BANK_PIN}` in [sendMoneySteps] (bank / secondary PIN after amount). */
    var transferBankPinPlain: String
        get() = prefs.getString(KEY_TRANSFER_BANK_PIN, "") ?: ""
        set(v) = prefs.edit().putString(KEY_TRANSFER_BANK_PIN, v.trim()).apply()

    /** BANK / PHONE are built in; FLOW runs the portal-built [UssdFlow] named by [transferFlowKey]. */
    enum class TransferMethod { BANK, PHONE, FLOW }

    /** Which transfer flow [sendMoneySteps]/[sendMoneyStepsPhone]/[activeFlow] to use for the auto-send. */
    var transferMethod: TransferMethod
        // Built-in Bank / Phone transfers are retired: every transfer runs an admin-built flow.
        get() = TransferMethod.FLOW
        set(v) = prefs.edit()
            .putString(
                KEY_TRANSFER_METHOD,
                when (v) {
                    TransferMethod.PHONE -> "phone"
                    TransferMethod.FLOW -> "flow"
                    TransferMethod.BANK -> "bank"
                },
            )
            .apply()

    /** [UssdFlow.key] used when [transferMethod] is FLOW. */
    var transferFlowKey: String
        get() = prefs.getString(KEY_TRANSFER_FLOW, "").orEmpty()
        set(v) = prefs.edit().putString(KEY_TRANSFER_FLOW, v.trim()).apply()

    /** The chosen portal flow, or null (not FLOW, or the flow was deleted / turned off on the portal). */
    /** Balance steps to dial: the active flow's own code (e.g. eDahab *340*1#) or [balanceUssdSteps]. */
    val activeBalanceSteps: String
        get() = activeFlow?.takeIf { it.hasOwnBalanceSteps }?.let { f ->
            // {PIN} stays for the balance runner; Admin / Bank PIN steps are filled in here.
            f.balanceCode
                .replace("{PIN2}", flowPin2(f.key))
                .replace("{BANK_PIN}", transferBankPinPlain)
        } ?: balanceUssdSteps

    /** The chosen admin flow; the first active one when none is chosen or the chosen one was turned off. */
    val activeFlow: UssdFlow?
        get() {
            val store = UssdFlowStore(appContext)
            return transferFlowKey.takeIf { it.isNotEmpty() }?.let { store.find(it) } ?: store.all().firstOrNull()
        }

    /** `{RECIPIENT}` for a flow; each flow keeps its own (merchant number vs phone number). */
    fun flowRecipient(key: String): String = prefs.getString(KEY_FLOW_RECIPIENT_PREFIX + key, "").orEmpty()

    fun setFlowRecipient(key: String, v: String) =
        prefs.edit().putString(KEY_FLOW_RECIPIENT_PREFIX + key, v.trim()).apply()

    fun flowPin2(key: String): String = prefs.getString(KEY_FLOW_PIN2_PREFIX + key, "").orEmpty()

    fun setFlowPin2(key: String, v: String) =
        prefs.edit().putString(KEY_FLOW_PIN2_PREFIX + key, v.trim()).apply()

    /**
     * One USSD line for phone-number transfer: `*806*{RECIPIENT}*{AMOUNT}*{BANK_PIN}#`
     * (e.g. `*806*63xxxxxxx*0.5*1234#`). Popup PIN1 is auto-appended like `*800#` / `*220*…#`.
     */
    var sendMoneyStepsPhone: String
        get() = prefs.getString(KEY_SEND_STEPS_PHONE, DEFAULT_SEND_STEPS_PHONE) ?: DEFAULT_SEND_STEPS_PHONE
        set(v) = prefs.edit().putString(KEY_SEND_STEPS_PHONE, v).apply()

    /** Digits substituted for `{BANK_PIN}` (PIN2) in [sendMoneyStepsPhone]; kept separate from [transferBankPinPlain]. */
    var transferPhonePinPlain: String
        get() = prefs.getString(KEY_TRANSFER_PHONE_PIN, "") ?: ""
        set(v) = prefs.edit().putString(KEY_TRANSFER_PHONE_PIN, v.trim()).apply()

    /** Template for the currently selected [transferMethod] ("" when the chosen flow is gone). */
    val activeSendMoneySteps: String
        get() = when (transferMethod) {
            TransferMethod.PHONE -> sendMoneyStepsPhone
            TransferMethod.FLOW -> activeFlow?.toTemplate().orEmpty()
            TransferMethod.BANK -> sendMoneySteps
        }

    /** PIN2 for the currently selected [transferMethod]. */
    val activeTransferPin2: String
        get() = when (transferMethod) {
            TransferMethod.PHONE -> transferPhonePinPlain
            TransferMethod.FLOW ->
                if (activeFlow?.usesBankPin == true) transferBankPinPlain else flowPin2(transferFlowKey)
            TransferMethod.BANK -> transferBankPinPlain
        }

    /** `{RECIPIENT}` for the currently selected [transferMethod]. */
    val activeRecipient: String
        get() = if (transferMethod == TransferMethod.FLOW) flowRecipient(transferFlowKey) else recipientMsisdn

    /**
     * Why the selected transfer method can't send yet (string resource), or null when it can.
     * Checked before Start / auto-restart and before every dial, so nothing is ever dialed with a
     * placeholder recipient or a missing flow.
     */
    val activeTransferProblem: Int?
        get() = when (transferMethod) {
            TransferMethod.PHONE -> if (hasValidRecipient) null else R.string.toast_need_recipient
            TransferMethod.BANK -> null
            TransferMethod.FLOW -> {
                val flow = activeFlow
                when {
                    flow == null -> R.string.toast_flow_missing
                    flow.needsRecipient &&
                        !Regex("""^\+?\d{3,20}$""").matches(flowRecipient(flow.key)) -> R.string.toast_flow_need_recipient
                    flow.needsPin2 && flowPin2(flow.key).none { it.isDigit() } -> R.string.toast_flow_need_pin2
                    flow.usesBankPin && transferBankPinPlain.none { it.isDigit() } -> R.string.toast_flow_need_bank_pin
                    else -> null
                }
            }
        }

    /** Periodic bank balance USSD (*800*…*5*1*bank PIN#) — feature removed from UI; kept off. */
    var bankBalanceCheckEnabled: Boolean
        get() = false
        set(_) = Unit

    /** Milliseconds between bank balance checks (default 6 hours). */
    var bankBalanceCheckIntervalMs: Long
        get() {
            if (prefs.contains(KEY_BANK_BALANCE_INTERVAL_MS)) {
                return BankBalanceSchedule.coerceIntervalMs(
                    prefs.getLong(KEY_BANK_BALANCE_INTERVAL_MS, BankBalanceSchedule.DEFAULT_INTERVAL_MS),
                )
            }
            val legacyHours = prefs.getInt(
                KEY_BANK_BALANCE_INTERVAL_HOURS,
                DEFAULT_BANK_BALANCE_INTERVAL_HOURS,
            ).coerceIn(MIN_BANK_BALANCE_INTERVAL_HOURS, MAX_BANK_BALANCE_INTERVAL_HOURS)
            return legacyHours * 3_600_000L
        }
        set(v) = prefs.edit()
            .putLong(KEY_BANK_BALANCE_INTERVAL_MS, BankBalanceSchedule.coerceIntervalMs(v))
            .apply()

    var lastBankBalanceCheckAtMs: Long
        get() = prefs.getLong(KEY_BANK_BALANCE_CHECK_AT, 0L)
        set(v) = prefs.edit().putLong(KEY_BANK_BALANCE_CHECK_AT, v).apply()

    /** Parsed bank balance from last bank USSD (if any). */
    var lastBankBalancePlain: String
        get() = prefs.getString(KEY_LAST_BANK_BALANCE, "") ?: ""
        set(v) = prefs.edit().putString(KEY_LAST_BANK_BALANCE, v.trim()).apply()

    /** Raw USSD reply snippet from last bank balance check. */
    var lastBankBalanceReplyPlain: String
        get() = prefs.getString(KEY_LAST_BANK_BALANCE_REPLY, "") ?: ""
        set(v) = prefs.edit().putString(KEY_LAST_BANK_BALANCE_REPLY, v.trim()).apply()

    /**
     * Step-2 transfer amount for `{AMOUNT}`. **Leave empty** to use the balance value from the
     * current cycle ([lastParsedBalancePlain] / parsed amount).
     */
    var sendTransferAmountPlain: String
        get() = prefs.getString(KEY_SEND_TRANSFER_AMOUNT, "") ?: ""
        set(v) = prefs.edit().putString(KEY_SEND_TRANSFER_AMOUNT, v.trim()).apply()

    /** Last positive balance from USSD (updated whenever the monitor parses a balance). */
    var lastParsedBalancePlain: String
        get() = prefs.getString(KEY_LAST_PARSED_BALANCE, "") ?: ""
        set(v) {
            val plain = v.trim()
            val ed = prefs.edit().putString(KEY_LAST_PARSED_BALANCE, plain)
            if (plain.isNotEmpty()) {
                ed.putLong(KEY_LAST_PARSED_BALANCE_AT, System.currentTimeMillis())
            } else {
                ed.remove(KEY_LAST_PARSED_BALANCE_AT)
            }
            ed.apply()
        }

    /** Wall-clock ms when [lastParsedBalancePlain] was last updated; 0 if never. */
    val lastParsedBalanceAtMs: Long
        get() = prefs.getLong(KEY_LAST_PARSED_BALANCE_AT, 0L)

    /**
     * Shillings kept in the wallet when `{AMOUNT}` is taken from balance (empty transfer field).
     * For **SLSH** with *222#-style balance, Telesom requires send amount **> 500**; **USD** has no
     * that floor. Balance via *800# / *888# skips that minimum (any amount > 0 after reserve).
     */
    var transferReservePlain: String
        get() = prefs.getString(KEY_TRANSFER_RESERVE, DEFAULT_TRANSFER_RESERVE) ?: DEFAULT_TRANSFER_RESERVE
        set(v) = prefs.edit().putString(KEY_TRANSFER_RESERVE, v.trim()).apply()



    var loopIntervalSeconds: Int
        get() = prefs.getInt(KEY_INTERVAL, 1).coerceAtLeast(1)
        set(v) = prefs.edit().putInt(KEY_INTERVAL, v.coerceAtLeast(1)).apply()

    var stepDelayMs: Long
        get() = prefs.getLong(KEY_STEP_DELAY, DEFAULT_STEP_DELAY_MS).coerceAtLeast(80L)
        set(v) = prefs.edit().putLong(KEY_STEP_DELAY, v.coerceAtLeast(80L)).apply()

    /**
     * Pause between send-money USSD steps (PIN → 5 → 2 → 4 → amount…). Separate from [stepDelayMs]
     * so balance checks can stay fast while transfer waits longer on slow Telesom days.
     */
    var transferStepDelayMs: Long
        get() = prefs.getLong(KEY_TRANSFER_STEP_DELAY, DEFAULT_TRANSFER_STEP_DELAY_MS)
            .coerceIn(MIN_TRANSFER_STEP_DELAY_MS, MAX_TRANSFER_STEP_DELAY_MS)
        set(v) = prefs.edit()
            .putLong(KEY_TRANSFER_STEP_DELAY, v.coerceIn(MIN_TRANSFER_STEP_DELAY_MS, MAX_TRANSFER_STEP_DELAY_MS))
            .apply()

    /**
     * When [useAccessibilityUssdPin] is on, minimum pause after a full balance USSD run before the
     * next *222# (modem often errors if the gap is too short).
     */
    var axUssdMinCycleGapMs: Long
        get() = prefs.getLong(KEY_AX_USSD_MIN_GAP, DEFAULT_AX_USSD_MIN_CYCLE_GAP_MS)
            .coerceAtLeast(MIN_AX_USSD_CYCLE_GAP_MS)
        set(v) = prefs.edit().putLong(KEY_AX_USSD_MIN_GAP, v.coerceAtLeast(MIN_AX_USSD_CYCLE_GAP_MS))
            .apply()

    var subscriptionId: Int
        get() = prefs.getInt(KEY_SUB_ID, -1)
        set(v) = prefs.edit().putInt(KEY_SUB_ID, v).apply()

    /**
     * Use [UssdAccessibilityService] to type the PIN into the system USSD dialog.
     * Required on many devices where a second TelephonyManager USSD call for digits never completes.
     */
    var useAccessibilityUssdPin: Boolean
        get() = prefs.getBoolean(KEY_USE_AX_USSD_PIN, false)
        set(v) = prefs.edit().putBoolean(KEY_USE_AX_USSD_PIN, v).apply()

    /**
     * When true, the monitor listens for incoming SMS from sender [SMS_TRIGGER_SENDER] and runs
     * transfer USSD from the parsed amount. Periodic balance USSD is disabled.
     */
    var smsTriggerEnabled: Boolean
        get() = prefs.getBoolean(KEY_SMS_TRIGGER_ENABLED, false)
        set(v) = prefs.edit().putBoolean(KEY_SMS_TRIGGER_ENABLED, v).apply()

    /**
     * The user started the monitor and has not stopped it — after a reboot / app update it is
     * started again on its own ([BootReceiver]), in whatever mode [smsTriggerEnabled] says.
     */
    var monitorShouldRun: Boolean
        get() = prefs.getBoolean(KEY_MONITOR_SHOULD_RUN, false)
        set(v) = prefs.edit().putBoolean(KEY_MONITOR_SHOULD_RUN, v).apply()

    /**
     * Explicit dark theme. When false, soft light (paper).
     */
    var useDarkTheme: Boolean
        get() = prefs.getBoolean(KEY_USE_DARK_THEME, false)
        set(v) = prefs.edit().putBoolean(KEY_USE_DARK_THEME, v).apply()

    /** USSD timing override; absent key → [UssdTimingKeys.Def.defaultMs]. */
    fun ussdTimingMs(def: UssdTimingKeys.Def): Long {
        val base = if (prefs.contains(def.key)) prefs.getLong(def.key, def.defaultMs) else def.defaultMs
        return if (def.isIntCount) base.coerceAtLeast(def.minMs.coerceAtLeast(1L))
        else base.coerceAtLeast(def.minMs)
    }

    fun setUssdTimingMs(def: UssdTimingKeys.Def, value: Long) {
        val coerced = if (def.isIntCount) value.coerceAtLeast(def.minMs.coerceAtLeast(1L))
        else value.coerceAtLeast(def.minMs)
        prefs.edit().putLong(def.key, coerced).apply()
    }

    fun ussdTimingCsv(key: String, defaultCsv: String): String {
        if (!prefs.contains(key)) return defaultCsv
        val s = prefs.getString(key, defaultCsv)?.trim().orEmpty()
        return if (s.isEmpty()) defaultCsv else s
    }

    fun setUssdTimingCsv(key: String, value: String) {
        prefs.edit().putString(key, value.trim()).apply()
    }

    /** Once per install generation: clear saved USSD timings so new defaults reach old phones. */
    fun resetUssdTimingsOnce() {
        val flag = "ussd_timings_reset_v2"
        if (prefs.getBoolean(flag, false)) return
        clearUssdTimingOverrides()
        prefs.edit().putBoolean(flag, true).apply()
        Log.i(TAG, "USSD timings reset to defaults (one time)")
    }

    /** Clears all USSD timing keys so [UssdTimingKeys] built-in defaults apply again. */
    fun clearUssdTimingOverrides() {
        val e = prefs.edit()
        UssdTimingKeys.DEFINITIONS.forEach { d -> e.remove(d.key) }
        e.remove(UssdTimingKeys.KEY_AX_INJECT_KICK_DELAYS_MS)
        e.remove(UssdTimingKeys.KEY_AX_READ_CAPTURE_TICK_MS)
        e.remove(UssdTimingKeys.KEY_AX_READ_CAPTURE_FINALIZE_MS)
        e.apply()
    }

    /** One-time after advanced timing UI was removed — drop stale per-field overrides. */
    fun ensureBuiltInUssdTimingsOnly() {
        if (prefs.getBoolean(KEY_USSD_BUILTIN_TIMINGS_ONLY, false)) return
        clearUssdTimingOverrides()
        prefs.edit().putBoolean(KEY_USSD_BUILTIN_TIMINGS_ONLY, true).apply()
    }

    /**
     * One-time: replace older aggressive USSD timing overrides with the stable built-in defaults
     * (fewer MMI / stuck-dialog failures on slow OEMs).
     */
    fun ensureStableUssdTimingsV3() {
        if (prefs.getBoolean(KEY_USSD_STABLE_TIMINGS_V3, false)) return
        clearUssdTimingOverrides()
        prefs.edit()
            .putBoolean(KEY_USSD_STABLE_TIMINGS_V3, true)
            .putBoolean(KEY_USSD_BUILTIN_TIMINGS_ONLY, true)
            .apply()
    }

    /** One-time: balance opener *800# (was *222#); built-in send script if unset. */
    fun ensureBuiltinUssdScripts() {
        // 1.4.9, once: 1.4.8 moved phones to *801#, which answers with the SHILLING wallet — reports
        // and transfer amounts went wrong. Every phone on *801# goes back to *800# (+ PIN + "1").
        if (!prefs.getBoolean(KEY_BALANCE_800_RESTORED, false)) {
            val current = prefs.getString(KEY_BALANCE_STEPS, null)?.trim().orEmpty()
            val e800 = prefs.edit().putBoolean(KEY_BALANCE_800_RESTORED, true)
            if (current == SHILLING_BALANCE_STEPS) e800.putString(KEY_BALANCE_STEPS, DEFAULT_BALANCE_STEPS)
            e800.apply()
        }
        if (prefs.getBoolean(KEY_USSD_BUILTIN_SCRIPTS_V2, false)) return
        val e = prefs.edit()
        val bal = prefs.getString(KEY_BALANCE_STEPS, null)?.trim().orEmpty()
        if (bal.isEmpty() || bal == LEGACY_DEFAULT_BALANCE_STEPS || bal == SHILLING_BALANCE_STEPS) {
            e.putString(KEY_BALANCE_STEPS, DEFAULT_BALANCE_STEPS)
        }
        val send = prefs.getString(KEY_SEND_STEPS, null)?.trim().orEmpty()
        if (send.isEmpty()) {
            e.putString(KEY_SEND_STEPS, DEFAULT_SEND_STEPS)
        }
        e.putBoolean(KEY_USSD_BUILTIN_SCRIPTS_V2, true).apply()
    }

    /**
     * One-time: drop the old `4`/`1`/`{AMOUNT}` noise in the default send script that caused
     * bank-PIN skip / wrong-step interruptions when the transfer amount was a whole dollar.
     */
    fun ensureCleanSendScriptV3() {
        if (prefs.getBoolean(KEY_SEND_SCRIPT_V3, false)) return
        val send = prefs.getString(KEY_SEND_STEPS, null)?.trim().orEmpty()
        val looksLikeLegacyDefault =
            send.isEmpty() ||
                Regex("""(?m)^4\s*\n\s*1\s*\n\s*\{AMOUNT\}""").containsMatchIn(send) ||
                send.replace("\r\n", "\n") == LEGACY_DEFAULT_SEND_STEPS_WITH_4
        if (looksLikeLegacyDefault) {
            prefs.edit().putString(KEY_SEND_STEPS, DEFAULT_SEND_STEPS).apply()
            Log.i("SarifAuto", "ensureCleanSendScriptV3: installed clean send steps")
        }
        prefs.edit().putBoolean(KEY_SEND_SCRIPT_V3, true).apply()
    }

    // —— License (gate before full app use; RS256 JWT from Laravel, verified offline) ——
    /**
     * Signed in on this phone: a genuine token for this device is stored, whether or not the license
     * itself has ended. An ended license keeps the customer signed in (renew in Account → License);
     * only automation stops ([isLicenseActivated]).
     */
    val hasAccountToken: Boolean
        get() {
            val jwt = licenseJwt ?: return false
            if (!prefs.getBoolean(KEY_LICENSE_OK, false)) return false
            val r = LicenseJwtVerifier.verify(appContext, jwt, getOrCreateDeviceId(), ignoreExpiry = true)
            if (r == LicenseJwtVerifier.Result.ClockRollback) return true
            if (r != LicenseJwtVerifier.Result.Ok) {
                clearLicenseState()
                return false
            }
            return true
        }

    /** Account screens are open (splash / dashboard / settings gate). */
    val isAccountSignedIn: Boolean
        get() = isUserRegistered && isSessionActive && hasAccountToken

    /** Grace days after the license end during which sending continues (set on the portal). */
    val licenseGraceDays: Int
        get() = LicenseJwtVerifier.graceDays(licenseJwt)

    /** When sending really stops: license end + grace days (0 = no end date). */
    val licenseStopsAtMs: Long
        get() {
            val end = LicenseJwtVerifier.licenseEndMs(licenseJwt) ?: return 0L
            if (end <= 0L) return 0L
            return end + licenseGraceDays * 24L * 60 * 60 * 1000
        }

    /** License ended and its grace days are over: automation stops (still signed in). */
    val isLicenseEnded: Boolean
        get() {
            val stops = licenseStopsAtMs
            return stops in 1..System.currentTimeMillis()
        }

    /** The license is running: automation may start. */
    val isLicenseActivated: Boolean
        get() {
            val jwt = licenseJwt ?: return false
            if (!prefs.getBoolean(KEY_LICENSE_OK, false)) return false
            if (isLicenseEnded) {
                // Ended: stay signed in; ask the server now and then whether it was renewed.
                LicenseRefresher.maybeRefresh(appContext)
                return false
            }
            val deviceId = getOrCreateDeviceId()
            return when (LicenseJwtVerifier.verify(appContext, jwt, deviceId)) {
                LicenseJwtVerifier.Result.Ok -> {
                    prefs.edit().putLong(KEY_LICENSE_VERIFIED_AT, System.currentTimeMillis()).apply()
                    true
                }
                LicenseJwtVerifier.Result.Expired -> {
                    if (canRenewExpiredToken(jwt, deviceId)) {
                        // Token passed its 30-day `exp` but the paid license runs on: keep it and swap
                        // it for a new one (server accepts expired tokens at /license/refresh).
                        LicenseRefresher.maybeRefresh(appContext)
                        true
                    } else {
                        LicenseRefresher.maybeRefresh(appContext)
                        // Grace days after the license end: the genuine token still lets automation run.
                        LicenseJwtVerifier.verify(appContext, jwt, deviceId, ignoreExpiry = true) ==
                            LicenseJwtVerifier.Result.Ok
                    }
                }
                else -> {
                    clearLicenseState()
                    false
                }
            }
        }

    /**
     * An expired token stays usable for [EXPIRED_TOKEN_GRACE_MS] after its `exp` while the real
     * license end (`lexp`) is still ahead — time for the phone to get online and renew it. A revoke or
     * end on the portal still signs out at the next refresh. Old tokens without `lexp` are not kept.
     */
    private fun canRenewExpiredToken(jwt: String, deviceId: String): Boolean {
        val now = System.currentTimeMillis()
        val tokenExpMs = LicenseJwtVerifier.payloadExpMs(jwt) ?: return false
        if (now - tokenExpMs > EXPIRED_TOKEN_GRACE_MS) return false
        if (!LicenseJwtVerifier.hasLicenseEnd(jwt)) return false
        val licenseEndMs = LicenseJwtVerifier.licenseEndMs(jwt) ?: return false
        if (licenseEndMs in 1..now) return false
        return LicenseJwtVerifier.verify(appContext, jwt, deviceId, ignoreExpiry = true) ==
            LicenseJwtVerifier.Result.Ok
    }

    val licenseActivatedAtMs: Long
        get() = prefs.getLong(KEY_LICENSE_AT, 0L)

    /**
     * License end set on the portal (JWT `lexp`, else `exp`), wall-clock millis. Cached on login /
     * token refresh; falls back to decoding the JWT. 0 when unknown or the license has no end date.
     */
    val licenseExpiresAtMs: Long
        get() {
            val cached = prefs.getLong(KEY_LICENSE_EXPIRES_AT, 0L)
            if (cached > 0L) return cached
            val fromJwt = LicenseJwtVerifier.licenseEndMs(licenseJwt) ?: return 0L
            if (fromJwt > 0L) prefs.edit().putLong(KEY_LICENSE_EXPIRES_AT, fromJwt).apply()
            return fromJwt
        }

    /** When the stored token itself stops verifying (JWT `exp`) — refreshed well before ([LicenseRefresher]). */
    val licenseTokenExpiresAtMs: Long
        get() = LicenseJwtVerifier.payloadExpMs(licenseJwt) ?: 0L

    /**
     * Swaps in a token from `/license/refresh` (new end date after a portal change). Same checks as
     * login; keeps the activation time and key suffix.
     */
    fun replaceLicenseJwt(jwt: String, jwtPublicKeyPem: String): Boolean {
        // Server may omit the key; keep the one stored at login.
        val pem = jwtPublicKeyPem.trim().ifEmpty { this.jwtPublicKeyPem.orEmpty() }
        if (!pem.contains("BEGIN PUBLIC KEY")) return false
        val vr = LicenseJwtVerifier.verify(appContext, jwt.trim(), getOrCreateDeviceId(), pem)
        if (vr != LicenseJwtVerifier.Result.Ok) {
            Log.e(TAG, "refreshed JWT rejected: $vr")
            return false
        }
        prefs.edit()
            .putString(KEY_LICENSE_JWT, jwt.trim())
            .putString(KEY_JWT_PUBLIC_KEY_PEM, pem)
            .putBoolean(KEY_LICENSE_OK, true)
            .putLong(KEY_LICENSE_VERIFIED_AT, System.currentTimeMillis())
            .putLong(KEY_LICENSE_EXPIRES_AT, LicenseJwtVerifier.licenseEndMs(jwt.trim()) ?: 0L)
            .apply()
        return true
    }

    /** Last characters stored from the activated license key (for display only). */
    val licenseKeyStoredSuffix: String
        get() = prefs.getString(KEY_LICENSE_LAST4, "")?.trim().orEmpty()

    val licenseJwt: String?
        get() = prefs.getString(KEY_LICENSE_JWT, null)?.trim()?.takeIf { it.isNotEmpty() }

    val licenseLastVerifiedWallMs: Long
        get() = prefs.getLong(KEY_LICENSE_VERIFIED_AT, 0L)

    /** RS256 public key PEM from the license server (cached after login). */
    val jwtPublicKeyPem: String?
        get() = prefs.getString(KEY_JWT_PUBLIC_KEY_PEM, null)?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Stable phone-scoped device id for server binding (JWT `did` claim).
     * Derived from [Settings.Secure.ANDROID_ID] so uninstall/reinstall on the same
     * user + signing key keeps the same activation slot. Falls back to a stored UUID
     * only when ANDROID_ID is missing (rare / some emulators).
     */
    fun getOrCreateDeviceId(): String {
        val fingerprint = androidIdDeviceId()
        val stored = prefs.getString(KEY_DEVICE_ID, null)?.trim().orEmpty()
        if (fingerprint != null) {
            if (stored.isNotEmpty() && stored != fingerprint) {
                val legacy = prefs.getString(KEY_LEGACY_DEVICE_ID, null)?.trim().orEmpty()
                if (legacy.isEmpty()) {
                    prefs.edit().putString(KEY_LEGACY_DEVICE_ID, stored).apply()
                }
            }
            if (stored != fingerprint) {
                prefs.edit().putString(KEY_DEVICE_ID, fingerprint).apply()
            }
            return fingerprint
        }
        if (stored.isNotEmpty()) return stored
        val id = java.util.UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DEVICE_ID, id).apply()
        return id
    }

    /** Previous install UUID, if this build replaced it with ANDROID_ID. Used once on login. */
    fun peekLegacyDeviceId(): String? {
        val current = getOrCreateDeviceId()
        val legacy = prefs.getString(KEY_LEGACY_DEVICE_ID, null)?.trim().orEmpty()
        return legacy.takeIf { it.isNotEmpty() && it != current }
    }

    fun clearLegacyDeviceId() {
        prefs.edit().remove(KEY_LEGACY_DEVICE_ID).apply()
    }

    /** SHA-256 hex of a namespaced ANDROID_ID; never the raw value. */
    private fun androidIdDeviceId(): String? {
        val raw = Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
            ?.trim()
            .orEmpty()
        if (raw.isEmpty() || raw == "0" || raw.equals("unknown", ignoreCase = true)) {
            return null
        }
        return CryptoUtil.sha256Hex("$ANDROID_ID_HASH_PREFIX$raw")
    }

    /** Last JWT verify failure after login (cleared on success). */
    var lastLicenseVerifyFailure: LicenseJwtVerifier.Result? = null
        private set

    /**
     * Persists license after server activation. Validates signature, issuer, audience, device, exp
     * (offline) before storing.
     */
    fun setLicenseFromServerJwt(jwt: String, rawKeyForDisplay: String, jwtPublicKeyPem: String): Boolean {
        val pem = jwtPublicKeyPem.trim()
        if (pem.isEmpty() || !pem.contains("BEGIN PUBLIC KEY")) {
            Log.e(TAG, "JWT public key PEM missing or invalid")
            lastLicenseVerifyFailure = LicenseJwtVerifier.Result.BadSignature
            return false
        }
        val deviceId = getOrCreateDeviceId()
        val vr = LicenseJwtVerifier.verify(appContext, jwt.trim(), deviceId, pem)
        if (vr != LicenseJwtVerifier.Result.Ok) {
            lastLicenseVerifyFailure = vr
            Log.e(TAG, "JWT verify failed after login: $vr (expected iss=${BuildConfig.LICENSE_JWT_ISS} aud=${BuildConfig.LICENSE_JWT_AUD})")
            return false
        }
        lastLicenseVerifyFailure = null
        val k = rawKeyForDisplay.trim()
        val suffix = if (k.isEmpty()) "" else k.takeLast(4.coerceAtMost(k.length))
        val now = System.currentTimeMillis()
        val expiresAt = LicenseJwtVerifier.licenseEndMs(jwt.trim()) ?: 0L
        prefs.edit()
            .putString(KEY_LICENSE_JWT, jwt.trim())
            .putString(KEY_JWT_PUBLIC_KEY_PEM, pem)
            .putBoolean(KEY_LICENSE_OK, true)
            .putLong(KEY_LICENSE_AT, now)
            .putLong(KEY_LICENSE_VERIFIED_AT, now)
            .putLong(KEY_LICENSE_EXPIRES_AT, expiresAt)
            .putString(KEY_LICENSE_LAST4, suffix)
            .apply()
        return true
    }

    fun clearLicenseState() {
        prefs.edit()
            .remove(KEY_LICENSE_JWT)
            .remove(KEY_JWT_PUBLIC_KEY_PEM)
            .putBoolean(KEY_LICENSE_OK, false)
            .remove(KEY_LICENSE_AT)
            .remove(KEY_LICENSE_LAST4)
            .remove(KEY_LICENSE_VERIFIED_AT)
            .remove(KEY_LICENSE_EXPIRES_AT)
            .apply()
    }

    /** Local demo keys only; production uses [setLicenseFromServerJwt]. */
    fun activateLicenseOfflineDemo(rawKey: String): Boolean {
        if (!LicenseVerifier.isValid(rawKey)) return false
        val k = rawKey.trim()
        prefs.edit()
            .remove(KEY_LICENSE_JWT)
            .putBoolean(KEY_LICENSE_OK, true)
            .putLong(KEY_LICENSE_AT, System.currentTimeMillis())
            .putString(KEY_LICENSE_LAST4, k.takeLast(4.coerceAtMost(k.length)))
            .apply()
        return true
    }

    // —— Auth: phone + password (portal creates user; app matches after remote login is wired) ——
    val registeredPhoneDigits: String
        get() = prefs.getString(KEY_AUTH_PHONE, "")?.trim().orEmpty()

    val accountUsername: String
        get() = prefs.getString(KEY_ACCOUNT_USERNAME, "")?.trim().orEmpty()

    val accountExchangeNumber: String
        get() = prefs.getString(KEY_ACCOUNT_EXCHANGE, "")?.trim().orEmpty()

    fun setAccountProfile(username: String?, exchangeNumber: String?) {
        prefs.edit()
            .putString(KEY_ACCOUNT_USERNAME, username?.trim().orEmpty())
            .putString(KEY_ACCOUNT_EXCHANGE, exchangeNumber?.trim().orEmpty())
            .apply()
    }

    private val passwordHashSha256Hex: String
        get() = prefs.getString(KEY_AUTH_PASS_HASH, "") ?: ""

    val isSessionActive: Boolean
        get() = prefs.getBoolean(KEY_SESSION_ACTIVE, false)

    val isUserRegistered: Boolean
        get() = registeredPhoneDigits.isNotEmpty() && passwordHashSha256Hex.isNotEmpty()

    fun registerUser(phoneRaw: String, password: String): Boolean {
        val phone = normalizePhoneDigits(phoneRaw)
        if (phone.length !in AUTH_PHONE_MIN_LEN..AUTH_PHONE_MAX_LEN || password.length < 6) return false
        prefs.edit()
            .putString(KEY_AUTH_PHONE, phone)
            .putString(KEY_AUTH_PASS_HASH, CryptoUtil.sha256Hex(password))
            .putBoolean(KEY_SESSION_ACTIVE, true)
            .apply()
        return true
    }

    fun loginUser(phoneRaw: String, password: String): Boolean {
        val phone = normalizePhoneDigits(phoneRaw)
        if (phone.isEmpty() || password.isEmpty()) return false
        if (phone != registeredPhoneDigits) return false
        if (CryptoUtil.sha256Hex(password) != passwordHashSha256Hex) return false
        prefs.edit().putBoolean(KEY_SESSION_ACTIVE, true).apply()
        return true
    }

    /** True when [password] is this phone's app password (unlocking the settings). */
    fun verifyPassword(password: String): Boolean =
        passwordHashSha256Hex.isNotEmpty() && CryptoUtil.sha256Hex(password) == passwordHashSha256Hex

    /**
     * Settings form locked against accidental edits. Not set yet: locked once a PIN is saved
     * (already configured phones start locked), open on a fresh install.
     */
    var settingsLocked: Boolean
        get() = if (prefs.contains(KEY_SETTINGS_LOCKED)) prefs.getBoolean(KEY_SETTINGS_LOCKED, false) else pin.isNotEmpty()
        set(v) = prefs.edit().putBoolean(KEY_SETTINGS_LOCKED, v).apply()

    fun logout() {
        prefs.edit()
            .putBoolean(KEY_SESSION_ACTIVE, false)
            .remove(KEY_ACCOUNT_USERNAME)
            .remove(KEY_ACCOUNT_EXCHANGE)
            .apply()
    }

    /** USSD monitor may run only while signed in with a valid license JWT. */
    val mayRunAutomation: Boolean
        get() = isSessionActive && isLicenseActivated

    companion object {
        /** Placeholder only — never dialed (see [hasValidRecipient]). */
        const val DEFAULT_RECIPIENT = "xxxxxxx"
        private const val TAG = "SarifAuth"
        /** See [canRenewExpiredToken]. */
        private const val EXPIRED_TOKEN_GRACE_MS = 14 * 24 * 60 * 60_000L

        @Volatile private var store: android.content.SharedPreferences? = null

        private fun sharedStore(appContext: Context): android.content.SharedPreferences =
            store ?: synchronized(this) {
                store ?: EncryptedSharedPreferences.create(
                    appContext,
                    "sarif_secure",
                    MasterKey.Builder(appContext)
                        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                        .build(),
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                ).also { store = it }
            }

        private const val AUTH_PHONE_MIN_LEN = 8
        private const val AUTH_PHONE_MAX_LEN = 15

        /** Digits only, for comparison (e.g. 252634000111 or leading 0 stripped by user habit). */
        fun normalizePhoneDigits(raw: String): String {
            val d = raw.filter { it.isDigit() }
            if (d.length > AUTH_PHONE_MAX_LEN) return d.takeLast(AUTH_PHONE_MAX_LEN)
            return d
        }

        /** Used when PIN field is empty, for USSD follow-up and {PIN} substitution. */
        const val DEFAULT_SERVICE_PIN = "6690"

        /** Hormuud / EVC transaction SMS short code used when [smsTriggerEnabled] is on. */
        const val SMS_TRIGGER_SENDER = "898"
        /** Alternative deposit-SMS short code (same "u sariftay" text as 898). */
        const val SMS_SENDER_222 = "222"

        /** *800# + PIN + "1" (Itus Hadhaaga) = the DOLLAR balance. */
        const val DEFAULT_BALANCE_STEPS = "*800#"
        /** *801# answers with the shilling wallet — never use it for the dollar balance (1.4.8 bug). */
        internal const val SHILLING_BALANCE_STEPS = "*801#"
        private const val LEGACY_DEFAULT_BALANCE_STEPS = "*222#"
        /** Pre-v3 default that injected a fake menu `4` before `{AMOUNT}` (caused step noise). */
        private const val LEGACY_DEFAULT_SEND_STEPS_WITH_4 =
            "*800#\n{PIN}\n5\n2\n4\n1\n{AMOUNT}\n1\n{BANK_PIN}\n1"
        const val DEFAULT_SEND_STEPS =
            "*800#\n" +
                "{PIN}\n" +
                "5\n" +
                "2\n" +
                "{AMOUNT}\n" +
                "1\n" +
                "{BANK_PIN}\n" +
                "1"

        /** Phone-number transfer: `*806*PhoneNumber*Amount*PIN2#`, then popup asks for PIN1. */
        const val DEFAULT_SEND_STEPS_PHONE = "*806*{RECIPIENT}*{AMOUNT}*{BANK_PIN}#"

        /** Default step-2 transfer amount for {AMOUNT}. */
        const val DEFAULT_SEND_TRANSFER_AMOUNT = "500"

        /** Default reserve when using balance as {AMOUNT} (not full sweep). */
        const val DEFAULT_TRANSFER_RESERVE = "100"

        /** Extra time after first USSD before sending PIN (some networks are slow). */
        private const val DEFAULT_STEP_DELAY_MS = 200L

        /** Default pause between transfer menu steps (5, 2, 4, amount…). */
        const val DEFAULT_TRANSFER_STEP_DELAY_MS = 400L

        private const val MIN_TRANSFER_STEP_DELAY_MS = 80L
        private const val MAX_TRANSFER_STEP_DELAY_MS = 5_000L

        /** Default min gap between full balance USSD cycles when Accessibility PIN is used (ms). */
        const val DEFAULT_AX_USSD_MIN_CYCLE_GAP_MS = 1500L

        /** Floor for [axUssdMinCycleGapMs] (below this, *222# often fails on the next cycle). */
        private const val MIN_AX_USSD_CYCLE_GAP_MS = 250L

        private const val KEY_SETTINGS_LOCKED = "settings_locked"
        private const val KEY_PIN = "pin"
        private const val KEY_RECIPIENT = "recipient"
        private const val KEY_BALANCE_STEPS = "balance_steps"
        private const val KEY_BALANCE_800_RESTORED = "balance_800_restored"
        private const val KEY_SEND_STEPS = "send_steps"
        /** Default hours between bank balance USSD checks. */
        const val DEFAULT_BANK_BALANCE_INTERVAL_HOURS = 6

        private const val MIN_BANK_BALANCE_INTERVAL_HOURS = 1
        private const val MAX_BANK_BALANCE_INTERVAL_HOURS = 168

        private const val KEY_TRANSFER_BANK_PIN = "transfer_bank_pin"
        private const val KEY_TRANSFER_METHOD = "transfer_method"
        private const val KEY_SEND_STEPS_PHONE = "send_steps_phone"
        private const val KEY_TRANSFER_PHONE_PIN = "transfer_phone_pin"
        private const val KEY_TRANSFER_FLOW = "transfer_flow_key"
        private const val KEY_FLOW_RECIPIENT_PREFIX = "flow_recipient_"
        private const val KEY_FLOW_PIN2_PREFIX = "flow_pin2_"
        private const val KEY_BANK_BALANCE_ENABLED = "bank_balance_check_enabled"
        private const val KEY_BANK_BALANCE_INTERVAL_MS = "bank_balance_interval_ms"
        private const val KEY_BANK_BALANCE_INTERVAL_HOURS = "bank_balance_interval_hours"
        private const val KEY_BANK_BALANCE_CHECK_AT = "bank_balance_check_at_ms"
        private const val KEY_LAST_BANK_BALANCE = "last_bank_balance_plain"
        private const val KEY_LAST_BANK_BALANCE_REPLY = "last_bank_balance_reply_plain"
        private const val KEY_SEND_TRANSFER_AMOUNT = "send_transfer_amount"
        private const val KEY_LAST_PARSED_BALANCE = "last_parsed_balance"
        private const val KEY_LAST_PARSED_BALANCE_AT = "last_parsed_balance_at_ms"
        private const val KEY_TRANSFER_RESERVE = "transfer_reserve"
        private const val KEY_INTERVAL = "interval_sec"
        private const val KEY_STEP_DELAY = "step_delay_ms"
        private const val KEY_TRANSFER_STEP_DELAY = "transfer_step_delay_ms"
        private const val KEY_AX_USSD_MIN_GAP = "ax_ussd_min_cycle_gap_ms"
        private const val KEY_SUB_ID = "subscription_id"
        private const val KEY_USE_AX_USSD_PIN = "use_ax_ussd_pin"
        private const val KEY_SMS_TRIGGER_ENABLED = "sms_trigger_enabled"
        private const val KEY_MONITOR_SHOULD_RUN = "monitor_should_run"
        private const val KEY_USE_DARK_THEME = "use_dark_theme_v1"
        private const val KEY_USSD_BUILTIN_TIMINGS_ONLY = "ussd_builtin_timings_only_v1"
        private const val KEY_USSD_STABLE_TIMINGS_V3 = "ussd_stable_timings_v3"
        private const val KEY_USSD_BUILTIN_SCRIPTS_V2 = "ussd_builtin_scripts_v2"
        private const val KEY_SEND_SCRIPT_V3 = "ussd_send_script_v3"

        private const val KEY_LICENSE_OK = "license_ok"
        private const val KEY_LICENSE_AT = "license_activated_at_ms"
        private const val KEY_LICENSE_EXPIRES_AT = "license_expires_at_ms"
        private const val KEY_LICENSE_LAST4 = "license_last4"
        private const val KEY_LICENSE_JWT = "license_jwt"
        private const val KEY_JWT_PUBLIC_KEY_PEM = "jwt_public_key_pem"
        private const val KEY_LICENSE_VERIFIED_AT = "license_last_verified_wall_ms"
        private const val KEY_DEVICE_ID = "license_device_install_id"
        private const val KEY_LEGACY_DEVICE_ID = "license_device_legacy_uuid"
        private const val ANDROID_ID_HASH_PREFIX = "suge.android-id.v1:"
        private const val KEY_AUTH_PHONE = "auth_phone_digits"
        private const val KEY_AUTH_PASS_HASH = "auth_password_sha256"
        private const val KEY_SESSION_ACTIVE = "auth_session_active"
        private const val KEY_ACCOUNT_USERNAME = "account_username"
        private const val KEY_ACCOUNT_EXCHANGE = "account_exchange_number"
    }
}
