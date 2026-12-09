package com.sarif.auto

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Account → License: status, add / switch license key, and renew by paying through a channel the
 * admin set up and entering the transaction ID. The admin approves it on the portal; the new end
 * date then reaches the phone without signing out.
 */
class LicenseActivity : AppCompatActivity() {

    private lateinit var prefs: SecurePrefs
    private lateinit var root: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var renewBox: LinearLayout
    private var billing: BillingApi.Billing? = null

    private val dp get() = resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = SecurePrefs(this)
        if (!prefs.isAccountSignedIn) { finish(); return }
        title = getString(R.string.btn_license_renew)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(16), px(16), px(32))
        }
        setContentView(ScrollView(this).apply { addView(root) })

        statusText = TextView(this).apply { textSize = 16f; setPadding(0, 0, 0, px(8)) }
        root.addView(card("License", statusText))

        // —— License key ——
        val keyLayout = TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply { hint = "License key (SARIF-XXXX-…)" }
        val keyInput = TextInputEditText(keyLayout.context).apply {
            inputType = InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            maxLines = 1
        }
        keyLayout.addView(keyInput)
        val keyBtn = MaterialButton(this).apply { text = "Use this key" }
        keyBtn.setOnClickListener {
            val key = keyInput.text?.toString().orEmpty().trim()
            if (key.length < 4) { toast("Enter the license key"); return@setOnClickListener }
            keyBtn.isEnabled = false
            lifecycleScope.launch {
                try {
                    val (token, pem) = BillingApi.switchKey(prefs, key)
                    if (prefs.setLicenseFromServerJwt(token, key, pem)) {
                        keyInput.setText("")
                        toast("License key added")
                    } else {
                        toast("Could not verify the new license")
                    }
                } catch (e: Exception) {
                    toast(e.message ?: "Failed")
                } finally {
                    keyBtn.isEnabled = true
                    bindStatus(); loadBilling()
                }
            }
        }
        root.addView(card("License key", hint("Add the key you received. You stay signed in."), keyLayout, keyBtn))

        renewBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(card("Renew / pay", renewBox))

        bindStatus()
        loadBilling()
    }

    override fun onResume() {
        super.onResume()
        if (::statusText.isInitialized) {
            LicenseRefresher.refreshNowFromUi(this)
            lifecycleScope.launch { delay(2500); bindStatus() }
        }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    private fun bindStatus() {
        val end = prefs.licenseExpiresAtMs
        val fmt = DateFormat.getDateInstance(DateFormat.LONG)
        val (txt, color) = when {
            prefs.isLicenseActivated && end > 0 -> "Active until ${fmt.format(Date(end))}" to R.color.sarif_success
            prefs.isLicenseActivated -> "Active (no end date)" to R.color.sarif_success
            end > 0 -> "Ended on ${fmt.format(Date(end))} — automation is off until renewed" to R.color.sarif_error
            else -> "Not active — automation is off" to R.color.sarif_error
        }
        statusText.text = txt
        statusText.setTextColor(ContextCompat.getColor(this, color))
    }

    private fun loadBilling() {
        renewBox.removeAllViews()
        renewBox.addView(hint("Loading…"))
        lifecycleScope.launch {
            val b = try { BillingApi.load(prefs) } catch (e: Exception) {
                renewBox.removeAllViews()
                renewBox.addView(hint("Could not load plans: ${e.message}"))
                renewBox.addView(MaterialButton(this@LicenseActivity).apply { text = "Retry"; setOnClickListener { loadBilling() } })
                return@launch
            }
            billing = b
            if (b.payments.any { it.status == "approved" }) LicenseRefresher.refreshNowFromUi(this@LicenseActivity)
            bindRenew(b)
        }
    }

    private fun bindRenew(b: BillingApi.Billing) {
        renewBox.removeAllViews()
        if (b.plans.isEmpty() || b.channels.isEmpty()) {
            renewBox.addView(hint("Online payment is not set up yet. Contact support to renew."))
        } else {
            renewBox.addView(label("1. Choose a plan"))
            val plans = RadioGroup(this)
            b.plans.forEach { p ->
                plans.addView(RadioButton(this).apply { id = View.generateViewId(); tag = p.id; text = "${p.name} — ${p.days} days — ${p.price} ${p.currency}" })
            }
            (plans.getChildAt(0) as RadioButton).isChecked = true
            renewBox.addView(plans)

            renewBox.addView(label("2. Pay to"))
            val details = hint("")
            val channels = RadioGroup(this)
            b.channels.forEach { c ->
                channels.addView(RadioButton(this).apply { id = View.generateViewId(); tag = c.id; text = "${c.name}: ${c.accountNumber}" })
            }
            channels.setOnCheckedChangeListener { g, checked ->
                val c = b.channels.firstOrNull { it.id == g.findViewById<RadioButton>(checked)?.tag }
                details.text = listOfNotNull(
                    c?.accountName?.takeIf { it.isNotBlank() }?.let { "Name: $it" },
                    c?.instructions?.takeIf { it.isNotBlank() },
                ).joinToString("\n")
                details.visibility = if (details.text.isBlank()) View.GONE else View.VISIBLE
            }
            (channels.getChildAt(0) as RadioButton).isChecked = true
            renewBox.addView(channels)
            renewBox.addView(details)

            renewBox.addView(label("3. After paying, enter the transaction ID"))
            val (refLayout, refInput) = input("Transaction ID (e.g. EF261001.0938.A04515)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
            val (phoneLayout, phoneInput) = input("Phone you paid from", InputType.TYPE_CLASS_PHONE)
            phoneInput.setText(prefs.registeredPhoneDigits)
            renewBox.addView(refLayout); renewBox.addView(phoneLayout)
            val submit = MaterialButton(this).apply { text = "I have paid — send for approval" }
            submit.setOnClickListener {
                val ref = refInput.text?.toString().orEmpty().trim()
                if (ref.length < 3) { toast("Enter the transaction ID"); return@setOnClickListener }
                val planId = plans.findViewById<RadioButton>(plans.checkedRadioButtonId)?.tag as? Int ?: return@setOnClickListener
                val channelId = channels.findViewById<RadioButton>(channels.checkedRadioButtonId)?.tag as? Int ?: return@setOnClickListener
                submit.isEnabled = false
                lifecycleScope.launch {
                    try {
                        BillingApi.submitPayment(prefs, planId, channelId, ref, phoneInput.text?.toString().orEmpty().trim())
                        toast("Sent. Your license is extended once the payment is approved.")
                        loadBilling()
                    } catch (e: Exception) {
                        toast(e.message ?: "Failed")
                        submit.isEnabled = true
                    }
                }
            }
            renewBox.addView(submit)
        }

        if (b.payments.isNotEmpty()) {
            renewBox.addView(label("Your payments"))
            b.payments.forEach { p ->
                val status = when (p.status) { "pending" -> "⏳ Waiting approval"; "approved" -> "✅ Approved"; else -> "❌ Rejected" }
                renewBox.addView(hint("${p.createdAt.take(10)} · ${p.planName} · ${p.amount} ${p.currency} · ${p.channel}\n${p.reference} — $status" +
                    (if (p.note.isNotBlank()) " (${p.note})" else "")))
            }
        }
        renewBox.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Check status"
            setOnClickListener { LicenseRefresher.refreshNowFromUi(this@LicenseActivity); loadBilling(); lifecycleScope.launch { delay(2500); bindStatus() } }
        })
    }

    private fun card(title: String, vararg children: View) = MaterialCardView(this).apply {
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12) }
        radius = px(16).toFloat()
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(14), px(16), px(14))
            addView(TextView(context).apply { text = title; textSize = 18f; setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, 0, 0, px(8)) })
            children.forEach { addView(it) }
        })
    }

    private fun label(t: String) = TextView(this).apply {
        text = t; textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, px(12), 0, px(4))
    }

    private fun hint(t: String) = TextView(this).apply { text = t; textSize = 13f; gravity = Gravity.START; setPadding(0, px(2), 0, px(6)) }

    private fun input(h: String, type: Int): Pair<TextInputLayout, TextInputEditText> {
        val l = TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            hint = h
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) }
        }
        val e = TextInputEditText(l.context).apply { inputType = type; maxLines = 1 }
        l.addView(e)
        return l to e
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
