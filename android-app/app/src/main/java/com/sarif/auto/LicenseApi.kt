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

object LicenseApi {

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun activate(baseUrl: String, licenseKey: String, deviceId: String): String =
        withContext(Dispatchers.IO) {
            val url = "${baseUrl.trimEnd('/')}/api/v1/license/activate"
            val body = JSONObject()
                .put("license_key", licenseKey)
                .put("device_id", deviceId)
                .toString()
                .toRequestBody(jsonMedia)
            val req = Request.Builder().url(url).post(body).build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = runCatching { JSONObject(text).optString("message") }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                    throw IOException(msg ?: "HTTP ${resp.code}")
                }
                JSONObject(text).getString("token")
            }
        }

    sealed class RefreshResult {
        data class Ok(val token: String, val jwtPublicKeyPem: String) : RefreshResult()
        /** Server answered and said no (revoked, expired, not activated…). */
        data class Rejected(val code: Int, val message: String) : RefreshResult()
    }

    /** New token for the current license state (`/license/refresh`). Throws [IOException] when offline. */
    suspend fun refresh(baseUrl: String, bearerToken: String, deviceId: String): RefreshResult =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/v1/license/refresh")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $bearerToken")
                .post(JSONObject().put("device_id", deviceId).toString().toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
                if (resp.isSuccessful) {
                    RefreshResult.Ok(json.getString("token"), json.optString("jwt_public_key"))
                } else if (resp.code in 400..499) {
                    RefreshResult.Rejected(resp.code, json.optString("message"))
                } else {
                    throw IOException("HTTP ${resp.code}")
                }
            }
        }
}
