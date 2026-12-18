package com.sarif.auto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.json.JSONArray
import java.io.IOException
import java.util.concurrent.TimeUnit

object AuthApi {

    data class LoginResult(
        val token: String,
        val jwtPublicKeyPem: String,
        val username: String = "",
        val exchangeNumber: String = "",
        val phone: String = "",
        /** The portal set this password; the user must pick their own before the session starts. */
        val mustChangePassword: Boolean = false,
    )

    data class MonthUsagePayload(
        val period: String,
        val daysActive: Int,
        val transferCount: Int,
        val transferSum: String,
    )

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun login(
        baseUrl: String,
        phone: String,
        password: String,
        licenseKey: String,
        deviceId: String,
        agentCode: String? = null,
        previousDeviceId: String? = null,
    ): LoginResult = withContext(Dispatchers.IO) {
        val url = "${baseUrl.trimEnd('/')}/api/v1/auth/login"
        val payload = JSONObject()
            .put("phone", phone)
            .put("password", password)
            .put("device_id", deviceId)
        // First sign-in is phone + password; the key is added later in Account → License.
        if (licenseKey.isNotBlank()) payload.put("license_key", licenseKey)
        agentCode?.trim()?.takeIf { it.isNotEmpty() }?.let {
            payload.put("agent_code", it)
        }
        previousDeviceId?.trim()?.takeIf { it.isNotEmpty() && it != deviceId }?.let {
            payload.put("previous_device_id", it)
        }
        val body = payload.toString().toRequestBody(jsonMedia)
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .post(body)
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(text).optString("message") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                throw IOException(msg ?: "HTTP ${resp.code}${if (text.isNotBlank()) ": ${UserErrors.scrub(text.take(120))}" else ""}")
            }
            val json = JSONObject(text)
            val token = json.getString("token")
            val publicKey = resolveJwtPublicKeyPem(baseUrl, json)
            val account = json.optJSONObject("account")
            LoginResult(
                token = token,
                jwtPublicKeyPem = publicKey,
                username = account?.optString("username").orEmpty().trim(),
                exchangeNumber = account?.optString("exchange_number").orEmpty().trim(),
                phone = account?.optString("phone").orEmpty().trim(),
                mustChangePassword = account?.optBoolean("must_change_password", false) == true,
            )
        }
    }

    /** Replace the portal-issued password with the user's own (first sign-in). */
    suspend fun changePassword(
        baseUrl: String,
        phone: String,
        currentPassword: String,
        newPassword: String,
    ) = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("phone", phone)
            .put("current_password", currentPassword)
            .put("new_password", newPassword)
            .toString()
            .toRequestBody(jsonMedia)
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/v1/auth/change-password")
            .header("Accept", "application/json")
            .post(body)
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(text).optString("message") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                throw IOException(msg ?: "HTTP ${resp.code}")
            }
        }
    }

    /**
     * Upload monthly usage after login. Best-effort — failures should not block sign-in.
     */
    suspend fun syncUsage(
        baseUrl: String,
        bearerToken: String,
        deviceId: String,
        months: List<MonthUsagePayload>,
        appVersion: String,
        appVersionCode: Int,
    ) = withContext(Dispatchers.IO) {
        if (months.isEmpty()) return@withContext
        val url = "${baseUrl.trimEnd('/')}/api/v1/usage/sync"
        val monthsJson = JSONArray()
        months.forEach { m ->
            monthsJson.put(
                JSONObject()
                    .put("period", m.period)
                    .put("days_active", m.daysActive)
                    .put("transfer_count", m.transferCount)
                    .put("transfer_sum", m.transferSum)
            )
        }
        val body = JSONObject()
            .put("device_id", deviceId)
            .put("app_version", appVersion)
            .put("app_version_code", appVersionCode)
            .put("months", monthsJson)
            .toString()
            .toRequestBody(jsonMedia)
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $bearerToken")
            .post(body)
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(text).optString("message") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                throw IOException(msg ?: "HTTP ${resp.code}${if (text.isNotBlank()) ": ${UserErrors.scrub(text.take(120))}" else ""}")
            }
        }
    }

    /** Device status for the portal "Devices" page ([DeviceHeartbeat]). Best-effort. Returns the reply. */
    suspend fun sendHeartbeat(baseUrl: String, bearerToken: String, payload: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/v1/device/heartbeat")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $bearerToken")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    // 422 = the server rejected a field: say which, so it can be fixed.
                    val detail = runCatching {
                        val j = JSONObject(resp.body?.string().orEmpty())
                        j.optJSONObject("errors")?.let { e -> e.keys().asSequence().take(3).joinToString { k -> "$k: ${e.optJSONArray(k)?.optString(0)}" } }
                            ?: j.optString("message")
                    }.getOrNull().orEmpty()
                    throw IOException("HTTP ${resp.code} ${detail.take(300)}".trim())
                }
                runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrDefault(JSONObject())
            }
        }

    /** Transfer flows built on the portal ([UssdFlowSync]): `{version, flows:[…]}`. */
    suspend fun fetchUssdFlows(baseUrl: String, bearerToken: String): JSONObject =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/v1/ussd-flows")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $bearerToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                JSONObject(resp.body?.string().orEmpty())
            }
        }

    /** Fetches the PEM used to verify tokens signed by this license server. */
    suspend fun fetchJwtPublicKey(baseUrl: String): String = withContext(Dispatchers.IO) {
        val url = "${baseUrl.trimEnd('/')}/api/v1/auth/jwt-public-key"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(text).optString("message") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                throw IOException(msg ?: "HTTP ${resp.code}")
            }
            parseJwtPublicKeyPem(JSONObject(text))
        }
    }

    private suspend fun resolveJwtPublicKeyPem(baseUrl: String, loginJson: JSONObject): String {
        loginJson.optString("jwt_public_key").trim().takeIf { isPemPublicKey(it) }?.let { return it }
        return fetchJwtPublicKey(baseUrl)
    }

    private fun parseJwtPublicKeyPem(json: JSONObject): String {
        val pem = json.optString("jwt_public_key").trim()
        if (!isPemPublicKey(pem)) {
            throw IOException("Server jwt_public_key missing or invalid")
        }
        return pem
    }

    private fun isPemPublicKey(pem: String): Boolean =
        pem.contains("BEGIN PUBLIC KEY") && pem.contains("END PUBLIC KEY")
}
