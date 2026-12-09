package com.sarif.auto

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.NumberFormat

/**
 * Renew subscription: status, choose a period (plans priced in SLSH ≈ $ from the portal rate), pay a
 * merchant with one tap (dials the channel's pay code with the amount), then "I paid" — the admin
 * approves and the new end date reaches the phone without signing out.
 */
class LicenseActivity : AppCompatActivity() {

    private lateinit var prefs: SecurePrefs
    private lateinit var body: LinearLayout
    private var billing: BillingApi.Billing? = null
    private var selectedPlan: BillingApi.Plan? = null
    private var selectedChannel: BillingApi.Channel? = null

    private val navy = Color.parseColor("#0B1B3F")
    private val blue = Color.parseColor("#1E4FD8")
    private val blueSoft = Color.parseColor("#EAF0FF")
    private val red = Color.parseColor("#C62828")
    private val green = Color.parseColor("#2E7D32")
    private val muted = Color.parseColor("#5B6475")
    private val border = Color.parseColor("#D9DEE8")
    private val pageBg = Color.parseColor("#F3F5FA")

    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun money(n: Long) = NumberFormat.getIntegerInstance().format(n)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = SecurePrefs(this)
        if (!prefs.isAccountSignedIn) { finish(); return }
        supportActionBar?.hide()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pageBg) }
        root.addView(header())
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(16), px(16), px(32))
        }
        root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        render()
        load()
    }

    override fun onResume() {
        super.onResume()
        if (::body.isInitialized) {
            LicenseRefresher.refreshNowFromUi(this)
            lifecycleScope.launch { delay(2500); render() }
        }
    }

    // ——— Layout ———

    private fun header(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(px(16), px(18), px(16), px(22))
        background = GradientDrawable().apply {
            setColor(navy)
            cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, px(24).toFloat(), px(24).toFloat(), px(24).toFloat(), px(24).toFloat())
        }
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageButton(context).apply {
                setImageResource(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
                setColorFilter(Color.WHITE)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#22FFFFFF")) }
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(px(44), px(44)))
        }, LinearLayout.LayoutParams(-1, -2))
        addView(TextView(context).apply {
            text = "Renew subscription"; setTextColor(Color.WHITE); textSize = 20f; setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        addView(TextView(context).apply {
            text = prefs.accountUsername.ifBlank { prefs.registeredPhoneDigits }
            setTextColor(Color.parseColor("#C9D3EA")); textSize = 13f; gravity = Gravity.CENTER
        })
    }

    private fun card(selected: Boolean = false, fill: Int = Color.WHITE) = GradientDrawable().apply {
        setColor(if (selected) blueSoft else fill)
        cornerRadius = px(16).toFloat()
        setStroke(px(if (selected) 2 else 1), if (selected) blue else border)
    }

    private fun text(t: String, size: Float, color: Int = navy, bold: Boolean = false, center: Boolean = false) =
        TextView(this).apply {
            text = t; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            if (center) gravity = Gravity.CENTER
        }

    private fun section(t: String) = text(t, 15f, muted, bold = true).apply { setPadding(0, px(18), 0, px(8)) }

    private fun render() {
        body.removeAllViews()

        // Status
        val status = BillingStatus.current(this)
        body.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(px(16), px(14), px(16), px(14))
            addView(text("Subscription", 13f, muted))
            addView(text(status.text, 16f, if (status.level == BillingStatus.Level.OK) green else red, bold = true))
        })

        val b = billing
        if (b == null) {
            body.addView(text("Loading plans…", 14f, muted).apply { setPadding(0, px(20), 0, 0) })
            return
        }
        if (b.plans.isEmpty() || b.channels.isEmpty()) {
            body.addView(text("Online payment is not set up yet. Contact support to renew.", 14f, muted).apply {
                setPadding(0, px(20), 0, 0)
            })
        } else {
            val plan = selectedPlan ?: b.plans.first().also { selectedPlan = it }

            body.addView(section("1 · Choose a period"))
            val plans = LinearLayout(this)
            b.plans.forEachIndexed { i, p ->
                val sel = p.id == plan.id
                plans.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = card(sel)
                    setPadding(px(6), px(12), px(6), px(12))
                    addView(text(if (sel) "✓" else "○", 18f, if (sel) blue else border, bold = true, center = true))
                    addView(text(p.name, 14f, if (sel) blue else navy, bold = true, center = true))
                    if (p.priceSlsh > 0) {
                        addView(text(money(p.priceSlsh), 17f, if (sel) blue else navy, bold = true, center = true))
                        addView(text("SLSH · ≈ $${p.price}", 11f, muted, center = true))
                    } else {
                        addView(text("$${p.price}", 17f, if (sel) blue else navy, bold = true, center = true))
                    }
                    setOnClickListener { selectedPlan = p; render() }
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = px(8) })
            }
            body.addView(plans)

            body.addView(section("2 · Pay with"))
            b.channels.chunked(2).forEach { row ->
                val line = LinearLayout(this)
                row.forEachIndexed { i, c ->
                    line.addView(channelCard(c, plan), LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (i > 0) marginStart = px(10)
                        bottomMargin = px(10)
                    })
                }
                if (row.size == 1) line.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = px(10) })
                body.addView(line)
            }
            val amountText = if (plan.priceSlsh > 0) "SLSH ${money(plan.priceSlsh)} (≈ $${plan.price})" else "$${plan.price}"
            body.addView(text("Pay $amountText to the merchant: tap Pay, check the code, press call and enter your own PIN.", 13f, muted))

            val myPhone = b.phone.ifBlank { prefs.registeredPhoneDigits }
            body.addView(MaterialButton(this).apply {
                text = "✓ I paid from $myPhone — send for approval"
                isAllCaps = false
                setOnClickListener { submit(plan, selectedChannel ?: b.channels.first(), reference = "", phone = "") }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })
            body.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "I paid from another number"
                isAllCaps = false
                setOnClickListener { otherNumberDialog(plan, b) }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) })
        }

        if (b.payments.isNotEmpty()) {
            body.addView(section("Your payments"))
            b.payments.forEach { p ->
                val (label, color) = when (p.status) {
                    "pending" -> "⏳ Waiting for approval" to Color.parseColor("#B45309")
                    "approved" -> "✅ Approved" to green
                    else -> "❌ Rejected" to red
                }
                body.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = card()
                    setPadding(px(14), px(10), px(14), px(10))
                    addView(text("${p.planName} · ${p.amount} ${p.currency} · ${p.channel}", 14f, navy, bold = true))
                    addView(text(p.createdAt.take(10) + (if (p.reference.isNotBlank() && p.reference != "null") " · ${p.reference}" else ""), 12f, muted))
                    addView(text(label + (if (p.note.isNotBlank()) " — ${p.note}" else ""), 13f, color, bold = true))
                }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
            }
        }

        body.addView(text("Have a license key? Add it here", 14f, blue, center = true).apply {
            setPadding(0, px(18), 0, px(6))
            setOnClickListener { licenseKeyDialog() }
        })
        if (b.settings.supportPhone.isNotBlank()) {
            body.addView(text("Need help? Contact support", 14f, blue, center = true).apply {
                setPadding(0, px(6), 0, px(6))
                setOnClickListener { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + b.settings.supportPhone))) }
            })
        }
    }

    private fun channelCard(c: BillingApi.Channel, plan: BillingApi.Plan): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = card(selectedChannel?.id == c.id)
        setPadding(px(10), px(14), px(10), px(12))
        addView(text(c.name, 17f, navy, bold = true, center = true))
        if (c.company.isNotBlank()) addView(text(c.company, 13f, muted, center = true))
        addView(text("Merchant", 12f, muted, center = true).apply { setPadding(0, px(6), 0, 0) })
        addView(text(c.accountNumber, 17f, blue, bold = true, center = true))
        if (c.accountName.isNotBlank()) addView(text(c.accountName, 11f, muted, center = true))
        addView(MaterialButton(context).apply {
            text = "Pay"
            isAllCaps = false
            cornerRadius = px(22)
            setOnClickListener { pay(c, plan) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
    }

    // ——— Actions ———

    /** Opens the dialer with the channel's pay code (merchant + amount filled in); the user presses call. */
    private fun pay(c: BillingApi.Channel, plan: BillingApi.Plan) {
        selectedChannel = c
        render()
        val amount = if (c.payCurrency.equals("SLSH", true) && plan.priceSlsh > 0) {
            plan.priceSlsh.toString()
        } else {
            plan.price.trimEnd('0').trimEnd('.')
        }
        if (c.payCode.isBlank()) {
            toast("Send $amount ${c.payCurrency} to ${c.name} merchant ${c.accountNumber}")
            return
        }
        val code = c.payCode.replace("{MERCHANT}", c.accountNumber).replace("{AMOUNT}", amount)
        startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(code))))
    }

    private fun submit(plan: BillingApi.Plan, c: BillingApi.Channel, reference: String, phone: String) {
        lifecycleScope.launch {
            try {
                BillingApi.submitPayment(prefs, plan.id, c.id, reference, phone)
                toast("Sent. Your subscription is extended once the payment is approved.")
                load()
            } catch (e: Exception) {
                toast(e.message ?: "Failed")
            }
        }
    }

    private fun input(hint: String, type: Int): Pair<TextInputLayout, TextInputEditText> {
        val l = TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            this.hint = hint
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) }
        }
        val e = TextInputEditText(l.context).apply { inputType = type; maxLines = 1 }
        l.addView(e)
        return l to e
    }

    private fun otherNumberDialog(plan: BillingApi.Plan, b: BillingApi.Billing) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), px(4), px(20), 0) }
        val (pl, phone) = input("Phone you paid from", InputType.TYPE_CLASS_PHONE)
        val (rl, ref) = input("Transaction ID (e.g. EF261001.0938.A04515)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        box.addView(pl); box.addView(rl)
        MaterialAlertDialogBuilder(this)
            .setTitle("I paid from another number")
            .setView(box)
            .setPositiveButton("Send") { _, _ ->
                val p = phone.text?.toString().orEmpty().trim()
                val r = ref.text?.toString().orEmpty().trim()
                if (p.length < 6 || r.length < 3) { toast("Enter the phone and the transaction ID"); return@setPositiveButton }
                submit(plan, selectedChannel ?: b.channels.first(), r, p)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun licenseKeyDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), px(4), px(20), 0) }
        val (kl, key) = input("License key (SARIF-XXXX-…)", InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        box.addView(kl)
        MaterialAlertDialogBuilder(this)
            .setTitle("Add license key")
            .setView(box)
            .setPositiveButton("Use key") { _, _ ->
                val k = key.text?.toString().orEmpty().trim()
                if (k.length < 4) { toast("Enter the license key"); return@setPositiveButton }
                lifecycleScope.launch {
                    try {
                        val (token, pem) = BillingApi.switchKey(prefs, k)
                        toast(if (prefs.setLicenseFromServerJwt(token, k, pem)) "License key added" else "Could not verify the new license")
                    } catch (e: Exception) {
                        toast(e.message ?: "Failed")
                    }
                    render(); load()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun load() {
        lifecycleScope.launch {
            val b = try { BillingApi.load(prefs) } catch (e: Exception) {
                if (billing == null) {
                    body.addView(text("Could not load plans: ${e.message}", 14f, red).apply { setPadding(0, px(12), 0, 0) })
                    body.addView(MaterialButton(this@LicenseActivity).apply { text = "Retry"; setOnClickListener { load() } })
                }
                return@launch
            }
            billing = b
            BillingStatus.saveSettings(this@LicenseActivity, b.settings)
            LicenseExpiryReminder.schedule(this@LicenseActivity)
            if (b.payments.any { it.status == "approved" }) LicenseRefresher.refreshNowFromUi(this@LicenseActivity)
            render()
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
