package com.sarif.auto

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.sarif.auto.databinding.FragmentSettingsFormBinding

/**
 * Shared USSD configuration form — hosted in [DashboardActivity] (bottom nav) and [SettingsActivity].
 */
class SettingsFormFragment : Fragment() {

    private var _binding: FragmentSettingsFormBinding? = null
    private val binding get() = _binding!!

    private lateinit var prefs: SecurePrefs

    /** [setupSimSpinner] sets selection programmatically; ignore those [onItemSelected] callbacks. */
    private var simSpinnerSuppressSave = false

    /** [loadFields] sets the transfer-method radio programmatically; ignore that callback. */
    private var transferMethodSuppressSave = false

    /** [setupFlowSpinner] sets selection programmatically; ignore those callbacks. */
    private var flowSpinnerSuppressSave = false

    /** Portal flows offered under "Other USSD" (from [UssdFlowStore]). */
    private var flows: List<UssdFlow> = emptyList()

    /** Flow whose recipient / PIN2 are in the inputs right now (saved back to that flow). */
    private var shownFlowKey: String? = null

    /** Avoid restarting the monitor when settings were persisted but mode/SIM did not change. */
    private var lastPersistedMonitorKey: String? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsFormBinding.inflate(inflater, container, false)
        return PullToRefresh.wrap(binding.root) { if (_binding != null) { loadFields(); refreshAccessibilityStatus() } }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        HeaderChrome.attach(this, view)
        prefs = SecurePrefs(requireContext())
        prefs.ensureBuiltInUssdTimingsOnly()
        prefs.ensureStableUssdTimingsV3()
        prefs.ensureBuiltinUssdScripts()
        prefs.ensureCleanSendScriptV3()
        binding.btnSaveSettings.setOnClickListener {
            persistSettingsAndNotifyHome()
            // Saved = done: lock so a stray tap can't change PINs, numbers or timings.
            prefs.settingsLocked = true
            applyLockState()
            Toast.makeText(requireContext(), R.string.toast_settings_saved_locked, Toast.LENGTH_SHORT).show()
        }
        binding.btnSettingsLock.setOnClickListener {
            if (prefs.settingsLocked) askToUnlock() else {
                persistSettingsAndNotifyHome()
                prefs.settingsLocked = true
                applyLockState()
                Toast.makeText(requireContext(), R.string.toast_settings_saved_locked, Toast.LENGTH_SHORT).show()
            }
        }
        binding.radioTransferMethod.setOnCheckedChangeListener { _, _ ->
            updateTransferMethodFieldsVisibility()
            if (!transferMethodSuppressSave) saveFields()
        }
        binding.btnOpenAccessibility.setOnClickListener {
            (activity as? DashboardActivity)?.openAccessibilitySettings()
                ?: AccessibilityPermissionHelper.promptEnable(requireActivity())
        }
        binding.textAccessibilityRestrictedHint.setOnClickListener {
            AccessibilityPermissionHelper.acknowledgeDenialSeen(requireContext())
            Toast.makeText(requireContext(), R.string.toast_denial_acknowledged, Toast.LENGTH_LONG).show()
            refreshAccessibilityStatus()
            (activity as? DashboardActivity)?.openAccessibilitySettings()
                ?: AccessibilityPermissionHelper.promptEnable(requireActivity())
        }
        binding.btnRefreshFlows.setOnClickListener { syncFlows(showResult = true) }
        refreshAccessibilityStatus()
        setupSimSpinner()
        loadFields()
        lastPersistedMonitorKey = monitorConfigKey()
        setupKeyboardAwareScrolling()
        syncFlows(showResult = false)
        view.post { maybeAutoPromptAccessibilitySetup() }
    }

    /** Keep focused timing/PIN fields visible above the keyboard. */
    private fun setupKeyboardAwareScrolling() {
        val scroll = binding.settingsScroll
        val fields = listOf(
            binding.inputPin,
            binding.inputTransferBankPin,
            binding.inputTransferPhoneNumber,
            binding.inputTransferPhonePin2,
            binding.inputTransferFlowRecipient,
            binding.inputTransferFlowPin2,
        )
        for (field in fields) {
            field.setOnFocusChangeListener { v, hasFocus ->
                if (!hasFocus) return@setOnFocusChangeListener
                scroll.post {
                    if (_binding == null) return@post
                    val target = IntArray(2)
                    val scrollLoc = IntArray(2)
                    v.getLocationOnScreen(target)
                    scroll.getLocationOnScreen(scrollLoc)
                    val yInScroll = target[1] - scrollLoc[1] + scroll.scrollY
                    val visibleBottom = scroll.scrollY + scroll.height - v.height - 48
                    if (yInScroll > visibleBottom || yInScroll < scroll.scrollY) {
                        scroll.smoothScrollTo(0, (yInScroll - 80).coerceAtLeast(0))
                    }
                }
                // Second pass after IME resize settles.
                scroll.postDelayed({
                    if (_binding == null || !v.isFocused) return@postDelayed
                    val rect = android.graphics.Rect()
                    v.getDrawingRect(rect)
                    scroll.offsetDescendantRectToMyCoords(v, rect)
                    scroll.smoothScrollTo(0, (rect.top - 100).coerceAtLeast(0))
                }, 280)
            }
        }
    }

    private fun maybeAutoPromptAccessibilitySetup() {
        if (_binding == null) return
        val ctx = requireContext()
        if (!AccessibilityPermissionHelper.shouldAutoPromptSetup(ctx)) return
        AccessibilityPermissionHelper.markAutoPromptShown(ctx)
        (activity as? DashboardActivity)?.openAccessibilitySettings()
            ?: AccessibilityPermissionHelper.promptEnable(requireActivity())
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden && _binding != null) {
            // Bottom-nav uses hide/show; onPause often does not run while this tab is hidden, so
            // SIM / accessibility / scripts would not reach SecurePrefs unless the user tapped Save.
            persistSettingsAndNotifyHome()
        }
        if (!hidden && _binding != null) {
            loadFields()
            setupSimSpinner()
            loadFields()
            lastPersistedMonitorKey = monitorConfigKey()
            refreshAccessibilityStatus()
            syncFlows(showResult = false)
        }
    }

    override fun onPause() {
        super.onPause()
        // When Home is visible this fragment stays hidden; activity pause (e.g. USSD moveTaskToBack)
        // must not restart the monitor mid-cycle.
        if (_binding != null && !isHidden) {
            persistSettingsAndNotifyHome()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    fun refreshAccessibilityStatus() {
        if (_binding == null) return
        val ctx = requireContext()
        val on = UssdAccessibilityService.isEnabled(ctx)
        val needsDenial = AccessibilityPermissionHelper.needsTriggerDenialFirst(ctx)
        val needsRestricted = AccessibilityPermissionHelper.requiresRestrictedSettingsStep(ctx)
        binding.textAccessibilityStatus.setText(
            if (on) R.string.label_accessibility_status_on
            else R.string.label_accessibility_status_off
        )
        binding.textAccessibilityRestrictedHint.visibility =
            if (!on && needsRestricted && needsDenial) View.VISIBLE else View.GONE
        binding.btnOpenAccessibility.text = getString(
            when {
                on -> R.string.btn_accessibility_settings
                needsDenial -> R.string.btn_trigger_accessibility_denial
                needsRestricted -> R.string.btn_allow_restricted_settings
                else -> R.string.btn_open_accessibility_settings
            }
        )
    }

    private fun loadFields() {
        binding.inputPin.setText(prefs.pin)
        binding.inputTransferBankPin.setText(prefs.transferBankPinPlain)
        binding.inputTransferPhoneNumber.setText(prefs.recipientMsisdn)
        binding.inputTransferPhonePin2.setText(prefs.transferPhonePinPlain)
        setupTimingSpinner(binding.spinnerInterval, INTERVAL_S, prefs.loopIntervalSeconds.toLong())
        setupTimingSpinner(binding.spinnerStepDelay, STEP_DELAY_MS, prefs.stepDelayMs)
        setupTimingSpinner(binding.spinnerTransferStepDelay, TRANSFER_STEP_DELAY_MS, prefs.transferStepDelayMs)
        setupTimingSpinner(binding.spinnerAxUssdMinGap, AX_MIN_GAP_MS, prefs.axUssdMinCycleGapMs)
        if (prefs.smsTriggerEnabled) {
            binding.radioSmsTrigger.isChecked = true
        } else {
            binding.radioAutoUssd.isChecked = true
        }
        transferMethodSuppressSave = true
        try {
            when (prefs.transferMethod) {
                SecurePrefs.TransferMethod.PHONE -> binding.radioTransferMethodPhone.isChecked = true
                SecurePrefs.TransferMethod.FLOW -> binding.radioTransferMethodFlow.isChecked = true
                SecurePrefs.TransferMethod.BANK -> binding.radioTransferMethodBank.isChecked = true
            }
        } finally {
            transferMethodSuppressSave = false
        }
        setupFlowSpinner()
        updateTransferMethodFieldsVisibility()
        applyLockState()
    }

    // --- lock ---------------------------------------------------------------------------------

    /** Locked: every configuration input is read-only until unlocked with the app password. */
    private fun applyLockState() {
        if (_binding == null) return
        val locked = prefs.settingsLocked
        val editable = listOf<View>(
            binding.inputPin, binding.inputTransferBankPin,
            binding.inputTransferPhoneNumber, binding.inputTransferPhonePin2,
            binding.inputTransferFlowRecipient, binding.inputTransferFlowPin2,
            binding.radioTransferMethodBank, binding.radioTransferMethodPhone, binding.radioTransferMethodFlow,
            binding.spinnerTransferFlow, binding.btnRefreshFlows, binding.spinnerSim,
            binding.spinnerInterval, binding.spinnerStepDelay, binding.spinnerTransferStepDelay, binding.spinnerAxUssdMinGap,
            binding.radioAutoUssd, binding.radioSmsTrigger, binding.btnSaveSettings,
        )
        for (v in editable) {
            v.isEnabled = !locked
            (v.parent?.parent as? TextInputLayout)?.isEnabled = !locked
            v.alpha = if (locked && v !is TextInputEditText) 0.6f else 1f
        }
        if (locked) binding.root.findFocus()?.clearFocus()
        binding.btnSettingsLock.setText(if (locked) R.string.settings_locked_tap_to_unlock else R.string.settings_unlocked_tap_to_lock)
        binding.btnSettingsLock.setIconResource(R.drawable.ic_perm_lock)
    }

    /** Unlock after a confirm (no password): the lock only guards against accidental taps. */
    private fun askToUnlock() {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.settings_unlock_title)
            .setMessage(R.string.settings_unlock_confirm)
            .setPositiveButton(R.string.settings_unlock_button) { _, _ -> unlock() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun unlock() {
        prefs.settingsLocked = false
        applyLockState()
        Toast.makeText(requireContext(), R.string.toast_settings_unlocked, Toast.LENGTH_SHORT).show()
    }

    // --- timing dropdowns -----------------------------------------------------------------------

    /**
     * Choices from the fastest safe value up to normal, plus one for slow network days. A saved
     * value that is not a choice (set before 1.4.7) stays, listed as "custom".
     */
    private class TimingChoices(val values: List<Long>, val normal: Long, val seconds: Boolean = false)

    private fun timingLabel(c: TimingChoices, v: Long): String {
        val amount = if (c.seconds) getString(R.string.timing_value_s, v) else getString(R.string.timing_value_ms, v)
        val tag = when {
            v !in c.values -> R.string.timing_tag_custom
            v == c.values.first() -> R.string.timing_tag_fastest
            v == c.normal -> R.string.timing_tag_normal
            v > c.normal && v == c.values.last() -> R.string.timing_tag_slow_network
            else -> 0
        }
        return if (tag == 0) amount else "$amount · ${getString(tag)}"
    }

    private fun timingValues(c: TimingChoices, current: Long): List<Long> =
        if (current in c.values) c.values else (c.values + current).sorted()

    private fun setupTimingSpinner(spinner: Spinner, c: TimingChoices, current: Long) {
        val values = timingValues(c, current)
        spinner.adapter = ArrayAdapter(
            requireContext(),
            R.layout.item_timing_dropdown,
            values.map { timingLabel(c, it) },
        )
        spinner.tag = values
        spinner.setSelection(values.indexOf(current).coerceAtLeast(0))
    }

    @Suppress("UNCHECKED_CAST")
    private fun spinnerValue(spinner: Spinner, fallback: Long): Long =
        (spinner.tag as? List<Long>)?.getOrNull(spinner.selectedItemPosition) ?: fallback

    private fun updateTransferMethodFieldsVisibility() {
        if (_binding == null) return
        // Only admin flows: hide the built-in Bank / Phone choices and always show the flow picker.
        binding.radioTransferMethodBank.visibility = View.GONE
        binding.radioTransferMethodPhone.visibility = View.GONE
        if (!binding.radioTransferMethodFlow.isChecked) binding.radioTransferMethodFlow.isChecked = true
        binding.groupTransferPhoneFields.visibility =
            if (binding.radioTransferMethodPhone.isChecked) View.VISIBLE else View.GONE
        binding.groupTransferFlowFields.visibility =
            if (binding.radioTransferMethodFlow.isChecked) View.VISIBLE else View.GONE
    }

    /** Fills the flow picker from [UssdFlowStore], keeping the saved choice selected. */
    private fun setupFlowSpinner() {
        if (_binding == null) return
        flows = UssdFlowStore(requireContext()).all()
        flowSpinnerSuppressSave = true
        try {
            binding.spinnerTransferFlow.adapter = ArrayAdapter(
                requireContext(),
                android.R.layout.simple_spinner_dropdown_item,
                flows.map { it.name },
            )
            val idx = flows.indexOfFirst { it.key == prefs.transferFlowKey }.coerceAtLeast(0)
            if (flows.isNotEmpty()) binding.spinnerTransferFlow.setSelection(idx)
            showFlowFields(flows.getOrNull(idx))
            binding.spinnerTransferFlow.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (_binding == null || flowSpinnerSuppressSave) return
                    val picked = flows.getOrNull(position) ?: return
                    if (picked.key == shownFlowKey) return
                    saveShownFlowFields()
                    showFlowFields(picked)
                    saveFields()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        } finally {
            binding.spinnerTransferFlow.post { flowSpinnerSuppressSave = false }
        }
    }

    /** Shows [flow]'s own recipient / PIN2 with the labels set on the portal. */
    private fun showFlowFields(flow: UssdFlow?) {
        shownFlowKey = flow?.key
        // No description / steps text under the picker: the flow name is enough.
        binding.textTransferFlowInfo.visibility = View.GONE
        binding.textTransferFlowInfo.text = when {
            flow == null -> getString(R.string.transfer_flow_none)
            else -> listOfNotNull(
                flow.description.takeIf { it.isNotEmpty() },
                getString(R.string.transfer_flow_steps, flow.toTemplate().lines().joinToString(" → ")),
            ).joinToString("\n")
        }
        binding.layoutTransferFlowRecipient.visibility =
            if (flow?.needsRecipient == true) View.VISIBLE else View.GONE
        // Second PIN of the flow: its own Admin PIN, or the app's saved Bank PIN.
        binding.layoutTransferFlowPin2.visibility =
            if (flow?.needsPin2 == true || flow?.usesBankPin == true) View.VISIBLE else View.GONE
        binding.layoutTransferFlowRecipient.hint = flow?.recipientLabel
        binding.layoutTransferFlowPin2.hint =
            if (flow?.usesBankPin == true) getString(R.string.flow_bank_pin_label) else flow?.pin2Label
        binding.inputTransferFlowRecipient.setText(flow?.let { prefs.flowRecipient(it.key) }.orEmpty())
        binding.inputTransferFlowPin2.setText(
            flow?.let { if (it.usesBankPin) prefs.transferBankPinPlain else prefs.flowPin2(it.key) }.orEmpty()
        )
        shownFlowUsesBankPin = flow?.usesBankPin == true
        // The flow's card always shows: Service PIN, plus its number / second PIN when it needs them.
        binding.cardTransferFlowFields.visibility = View.VISIBLE
        arrangeFlowFields()
        binding.groupTransferFlowFields.visibility = View.VISIBLE
    }

    private var shownFlowUsesBankPin = false

    /**
     * Two fields share one row (Service PIN + merchant number, or Service PIN + Bank PIN);
     * with three, the number gets its own row under them.
     */
    private fun arrangeFlowFields() {
        val rec = binding.layoutTransferFlowRecipient
        val row1 = binding.rowTransferFlowFields1
        val row2 = binding.rowTransferFlowFields2
        val pin2Shown = binding.layoutTransferFlowPin2.visibility == View.VISIBLE
        val target = if (pin2Shown) row2 else row1
        if (rec.parent !== target) {
            (rec.parent as? ViewGroup)?.removeView(rec)
            target.addView(rec)
        }
        rec.setPadding(if (target === row1) (8 * resources.displayMetrics.density).toInt() else 0, rec.paddingTop, 0, rec.paddingBottom)
        row2.visibility = if (row2.childCount > 0 && rec.visibility == View.VISIBLE && target === row2) View.VISIBLE else View.GONE
    }

    private fun saveShownFlowFields() {
        val key = shownFlowKey ?: return
        prefs.setFlowRecipient(key, binding.inputTransferFlowRecipient.text?.toString().orEmpty())
        val secondPin = binding.inputTransferFlowPin2.text?.toString().orEmpty()
        if (shownFlowUsesBankPin) prefs.transferBankPinPlain = secondPin else prefs.setFlowPin2(key, secondPin)
    }

    /** Downloads the portal's flows; [showResult] when the user tapped Refresh. */
    private fun syncFlows(showResult: Boolean) {
        val ctx = context?.applicationContext ?: return
        UssdFlowSync.syncIfChanged(ctx, serverVersion = null) { ok ->
            val root = _binding?.root ?: return@syncIfChanged
            root.post {
                if (_binding == null) return@post
                saveShownFlowFields()
                setupFlowSpinner()
                if (showResult) {
                    Toast.makeText(
                        ctx,
                        if (ok) R.string.toast_flows_updated else R.string.toast_flows_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    private fun monitorConfigKey(): String = with(prefs) {
        "$smsTriggerEnabled|$subscriptionId"
    }

    /** @return true when monitor mode or SIM selection changed (needs service refresh). */
    private fun persistSettingsAndNotifyHome(): Boolean {
        saveFields()
        val key = monitorConfigKey()
        val monitorConfigChanged = key != lastPersistedMonitorKey
        lastPersistedMonitorKey = key
        (activity as? DashboardActivity)?.refreshHomeAfterSettingsChange()
        if (monitorConfigChanged) {
            BalanceMonitorService.reconfigureFromSettings(requireContext())
        }
        return monitorConfigChanged
    }

    private fun saveFields() {
        prefs.pin = binding.inputPin.text?.toString().orEmpty()
        prefs.transferBankPinPlain = binding.inputTransferBankPin.text?.toString()?.trim().orEmpty()
        prefs.recipientMsisdn = binding.inputTransferPhoneNumber.text?.toString()?.trim().orEmpty()
        prefs.transferPhonePinPlain = binding.inputTransferPhonePin2.text?.toString()?.trim().orEmpty()
        prefs.transferMethod = when {
            binding.radioTransferMethodPhone.isChecked -> SecurePrefs.TransferMethod.PHONE
            binding.radioTransferMethodFlow.isChecked -> SecurePrefs.TransferMethod.FLOW
            else -> SecurePrefs.TransferMethod.BANK
        }
        shownFlowKey?.let { prefs.transferFlowKey = it }
        saveShownFlowFields()
        prefs.loopIntervalSeconds = spinnerValue(binding.spinnerInterval, prefs.loopIntervalSeconds.toLong()).toInt()
        prefs.stepDelayMs = spinnerValue(binding.spinnerStepDelay, prefs.stepDelayMs)
        prefs.transferStepDelayMs = spinnerValue(binding.spinnerTransferStepDelay, prefs.transferStepDelayMs)
        prefs.axUssdMinCycleGapMs = spinnerValue(binding.spinnerAxUssdMinGap, prefs.axUssdMinCycleGapMs)

        val sel = binding.spinnerSim.selectedItemPosition
        val subs = readSubscriptions()
        prefs.subscriptionId = if (sel > 0 && sel <= subs.size) {
            subs[sel - 1].subscriptionId
        } else {
            -1
        }
        // Mutual exclusive modes: both use Accessibility for USSD PIN entry.
        val smsMode = binding.radioSmsTrigger.isChecked
        prefs.smsTriggerEnabled = smsMode
        prefs.useAccessibilityUssdPin = true
        UssdPinBridge.applyRuntimeUssdTimings(prefs)
    }

    /**
     * Android lets no app force the SIM of a USSD dial; with "Ask always" the app taps the chosen SIM
     * in the picker. Warn when the phone's default call SIM is the other one.
     */
    private fun updateSimWarning(chosen: SubscriptionInfo?, subs: List<SubscriptionInfo>) {
        val warn = binding.textSimWarning
        val defaultVoice = SubscriptionManager.getDefaultVoiceSubscriptionId()
        val other = subs.firstOrNull { it.subscriptionId == defaultVoice }
        if (chosen == null || subs.size < 2 || other == null || other.subscriptionId == chosen.subscriptionId) {
            warn.visibility = View.GONE
            return
        }
        warn.text = getString(R.string.sim_warning_other_default, other.displayName, chosen.displayName)
        warn.visibility = View.VISIBLE
    }

    private fun setupSimSpinner() {
        simSpinnerSuppressSave = true
        try {
            val subs = readSubscriptions()
            val labels = mutableListOf<String>()
            labels.add(getString(R.string.sim_default))
            subs.forEach { info ->
                // SIM name + slot ("Telesom — SIM 2"); carrierName is the network state ("No service").
                val name = info.displayName?.toString()?.trim().orEmpty()
                    .ifEmpty { info.carrierName?.toString().orEmpty() }.ifEmpty { "Subscription ${info.subscriptionId}" }
                labels.add(getString(R.string.sim_option, name, info.simSlotIndex + 1))
            }
            binding.spinnerSim.adapter = ArrayAdapter(
                requireContext(),
                android.R.layout.simple_spinner_dropdown_item,
                labels
            )
            val target = prefs.subscriptionId
            when {
                target >= 0 -> {
                    val idx = subs.indexOfFirst { it.subscriptionId == target }
                    if (idx >= 0) {
                        binding.spinnerSim.setSelection(idx + 1)
                    } else {
                        binding.spinnerSim.setSelection(0)
                    }
                }
                else -> binding.spinnerSim.setSelection(0)
            }
            binding.spinnerSim.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (_binding == null) return
                    updateSimWarning(subs.getOrNull(position - 1), subs)
                    if (simSpinnerSuppressSave) return
                    saveFields()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        } finally {
            binding.spinnerSim.post { simSpinnerSuppressSave = false }
        }
    }

    private companion object {
        /** Balance loop wait: 1 s is both the fastest and the default; 5 s for a slow network. */
        val INTERVAL_S = TimingChoices(listOf(1L, 2L, 3L, 5L, 7L, 10L, 15L, 20L, 25L), normal = 1L, seconds = true)
        /** Balance step delay: 80 ms is the floor SecurePrefs allows; 200 ms is the default. */
        val STEP_DELAY_MS = TimingChoices(listOf(80L, 120L, 160L, 200L, 300L), normal = 200L)
        /** Transfer step delay: 400 ms default; slower networks need ~600–800. */
        val TRANSFER_STEP_DELAY_MS = TimingChoices(listOf(200L, 300L, 400L, 600L), normal = 400L)
        /** Gap after a balance cycle: 1500 ms default (shorter and the next *222# often fails). */
        val AX_MIN_GAP_MS = TimingChoices(listOf(800L, 1000L, 1500L, 2500L), normal = 1500L)
    }

    private fun readSubscriptions(): List<SubscriptionInfo> {
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }
        val sm = requireContext().getSystemService(SubscriptionManager::class.java) ?: return emptyList()
        return sm.activeSubscriptionInfoList?.sortedBy { it.simSlotIndex } ?: emptyList()
    }
}
