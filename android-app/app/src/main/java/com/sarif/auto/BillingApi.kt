package com.sarif.auto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** In-app renewal: plans, payment channels, "I paid" and switching the license key (signed with the license token). */
object BillingApi {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    data class Plan(val id: Int, val name: String, val days: Int, val price: String, val currency: String)
    data class Channel(val id: Int, val name: String, val accountNumber: String, val accountName: String, val instructions: String)
    data class Payment(val planName: String, val amount: String, val currency: String, val channel: String,
                       val reference: String, val status: String, val note: String, val createdAt: String)
    data class Billing(val status: String, val expiresAt: String, val plans: List<Plan>,
                       val channels: List<Channel>, val payments: List<Payment>)

    private suspend fun post(prefs: SecurePrefs, path: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val token = prefs.licenseJwt ?: throw IOException("Not signed in")
        body.put("device_id", prefs.getOrCreateDeviceId())
        val req = Request.Builder()
            .url("${BuildConfig.LICENSE_API_BASE_URL.trimEnd('/')}/api/v1/$path")
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $token")
            .post(body.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
            if (!resp.isSuccessful) {
                throw IOException(json.optString("message").ifBlank { "HTTP ${resp.code}" })
            }
            json
        }
    }

    suspend fun load(prefs: SecurePrefs): Billing {
        val j = post(prefs, "billing", JSONObject())
        val lic = j.optJSONObject("license") ?: JSONObject()
        fun <T> list(key: String, map: (JSONObject) -> T): List<T> {
            val a = j.optJSONArray(key) ?: return emptyList()
            return (0 until a.length()).map { map(a.getJSONObject(it)) }
        }
        return Billing(
            status = lic.optString("status"),
            expiresAt = lic.optString("expires_at").takeUnless { it == "null" }.orEmpty(),
            plans = list("plans") { Plan(it.optInt("id"), it.optString("name"), it.optInt("days"), it.optString("price"), it.optString("currency")) },
            channels = list("channels") {
                Channel(it.optInt("id"), it.optString("name"), it.optString("account_number"),
                    it.optString("account_name").takeUnless { s -> s == "null" }.orEmpty(),
                    it.optString("instructions").takeUnless { s -> s == "null" }.orEmpty())
            },
            payments = list("payments") {
                Payment(it.optString("plan"), it.optString("amount"), it.optString("currency"),
                    it.optString("channel"), it.optString("reference"), it.optString("status"),
                    it.optString("note").takeUnless { s -> s == "null" }.orEmpty(), it.optString("created_at"))
            },
        )
    }

    suspend fun submitPayment(prefs: SecurePrefs, planId: Int, channelId: Int, reference: String, payerPhone: String) {
        post(prefs, "billing/payments", JSONObject()
            .put("plan_id", planId).put("channel_id", channelId)
            .put("reference", reference).put("payer_phone", payerPhone))
    }

    /** @return token + public key for [SecurePrefs.setLicenseFromServerJwt]. */
    suspend fun switchKey(prefs: SecurePrefs, key: String): Pair<String, String> {
        val j = post(prefs, "license/switch", JSONObject().put("license_key", key))
        return j.getString("token") to j.optString("jwt_public_key")
    }
}
