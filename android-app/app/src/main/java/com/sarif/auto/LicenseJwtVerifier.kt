package com.sarif.auto

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

object LicenseJwtVerifier {

    private const val TAG = "SarifAuth"
    private const val CLOCK_ROLLBACK_TOLERANCE_MS = 120_000L

    sealed class Result {
        data object Ok : Result()
        data object MissingToken : Result()
        data object BadSignature : Result()
        data object WrongDevice : Result()
        data object Expired : Result()
        data object InvalidClaims : Result()
        data object ClockRollback : Result()
    }

    /** JWT `exp` claim as epoch millis, or null if missing/unreadable. Does not verify signature. */
    fun payloadExpMs(jwt: String?): Long? {
        if (jwt.isNullOrBlank()) return null
        val parts = jwt.trim().split('.')
        if (parts.size != 3) return null
        return try {
            val expSec = decodeJwtJson(parts[1]).optLong("exp", 0L)
            if (expSec > 0L) expSec * 1000L else null
        } catch (_: Exception) {
            null
        }
    }

    /** True when the token carries the real license end (`lexp`; servers from 1.4.1 on). */
    fun hasLicenseEnd(jwt: String?): Boolean {
        val parts = jwt?.trim()?.split('.') ?: return false
        if (parts.size != 3) return false
        return try {
            decodeJwtJson(parts[1]).has("lexp")
        } catch (_: Exception) {
            false
        }
    }

    /** Grace days after `lexp` during which the app keeps sending (`grace` claim; 0 when absent). */
    fun graceDays(jwt: String?): Int {
        val parts = jwt?.trim()?.split('.') ?: return 0
        if (parts.size != 3) return 0
        return try {
            decodeJwtJson(parts[1]).optInt("grace", 0).coerceIn(0, 60)
        } catch (_: Exception) {
            0
        }
    }

    /**
     * Real license end from the `lexp` claim (millis; 0 = no end date). Falls back to `exp` for
     * tokens issued before the server sent `lexp` — `exp` is capped at the token TTL (30 days).
     */
    fun licenseEndMs(jwt: String?): Long? {
        if (jwt.isNullOrBlank()) return null
        val parts = jwt.trim().split('.')
        if (parts.size != 3) return null
        val payload = try {
            decodeJwtJson(parts[1])
        } catch (_: Exception) {
            return null
        }
        if (payload.has("lexp")) return payload.optLong("lexp", 0L).coerceAtLeast(0L) * 1000L
        return payloadExpMs(jwt)
    }

    /**
     * @param publicKeyPemOverride PEM from login response; when null uses cached server key, then asset fallback.
     */
    fun verify(
        context: Context,
        jwt: String?,
        deviceId: String,
        publicKeyPemOverride: String? = null,
        /** Skip the `exp` check only (signature, issuer, device… still checked). For renewing a token past its TTL. */
        ignoreExpiry: Boolean = false,
    ): Result {
        if (jwt.isNullOrBlank()) return Result.MissingToken

        val prefs = SecurePrefs(context)
        val now = System.currentTimeMillis()
        val last = prefs.licenseLastVerifiedWallMs
        if (last > 0 && now < last - CLOCK_ROLLBACK_TOLERANCE_MS) {
            return Result.ClockRollback
        }

        val pem = publicKeyPemOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: prefs.jwtPublicKeyPem
            ?: loadAssetPublicKeyPem(context)
        val publicKey = parseRsaPublicPem(pem)
        if (publicKey == null) {
            Log.e(TAG, "JWT verify: could not parse RSA public key PEM")
            return Result.BadSignature
        }

        val parts = jwt.trim().split('.')
        if (parts.size != 3) {
            Log.e(TAG, "JWT verify: expected 3 parts, got ${parts.size}")
            return Result.BadSignature
        }

        if (!verifyRs256Signature(parts[0], parts[1], parts[2], publicKey)) {
            Log.e(TAG, "JWT verify: RS256 signature check failed")
            return Result.BadSignature
        }

        val payload = try {
            decodeJwtJson(parts[1])
        } catch (e: Exception) {
            Log.e(TAG, "JWT verify: invalid payload JSON", e)
            return Result.BadSignature
        }

        val iss = payload.optString("iss", null)
        if (!issuerMatches(BuildConfig.LICENSE_JWT_ISS, iss)) {
            Log.e(TAG, "JWT verify: issuer mismatch got=$iss expected=${BuildConfig.LICENSE_JWT_ISS}")
            return Result.InvalidClaims
        }

        if (!audienceMatches(BuildConfig.LICENSE_JWT_AUD, payload.opt("aud"))) {
            Log.e(TAG, "JWT verify: audience mismatch got=${payload.opt("aud")} expected=${BuildConfig.LICENSE_JWT_AUD}")
            return Result.InvalidClaims
        }

        val expSec = payload.optLong("exp", 0L)
        if (expSec > 0L && !ignoreExpiry) {
            val expMs = expSec * 1000L
            if (expMs < now - CLOCK_ROLLBACK_TOLERANCE_MS) {
                return Result.Expired
            }
        }

        val did = payload.optString("did", null)
        if (did.isNullOrBlank() || did != deviceId) {
            return Result.WrongDevice
        }

        val jwtPhone = payload.optString("phone", null)
        if (!jwtPhone.isNullOrBlank()) {
            val registered = prefs.registeredPhoneDigits
            if (registered.isNotEmpty() && jwtPhone != registered) {
                return Result.InvalidClaims
            }
        }

        return Result.Ok
    }

    private fun verifyRs256Signature(
        headerPart: String,
        payloadPart: String,
        signaturePart: String,
        publicKey: RSAPublicKey,
    ): Boolean {
        return try {
            val signed = "$headerPart.$payloadPart".toByteArray(StandardCharsets.US_ASCII)
            val signature = Base64.getUrlDecoder().decode(signaturePart)
            val verifier = Signature.getInstance("SHA256withRSA")
            verifier.initVerify(publicKey)
            verifier.update(signed)
            verifier.verify(signature)
        } catch (e: Exception) {
            Log.e(TAG, "JWT verify: signature exception ${e.javaClass.simpleName}: ${e.message}", e)
            false
        }
    }

    private fun decodeJwtJson(part: String): JSONObject {
        val json = String(Base64.getUrlDecoder().decode(part), StandardCharsets.UTF_8)
        return JSONObject(json)
    }

    private fun issuerMatches(expected: String, actual: String?): Boolean {
        if (actual.isNullOrBlank()) return false
        if (normalizeIssuer(expected) == normalizeIssuer(actual)) return true
        // Same server host (e.g. APP_URL with/without a path or scheme): the RS256 signature already
        // proves the token came from our server.
        val host = { v: String -> runCatching { java.net.URI(v.trim()).host?.lowercase() }.getOrNull() }
        val a = host(actual); val b = host(BuildConfig.LICENSE_API_BASE_URL)
        return a != null && a == b
    }

    private fun normalizeIssuer(value: String): String = value.trim().trimEnd('/')

    private fun audienceMatches(expected: String, audClaim: Any?): Boolean {
        if (audClaim == null) return false
        return when (audClaim) {
            is String -> audClaim == expected
            is JSONArray -> (0 until audClaim.length()).any { audClaim.optString(it) == expected }
            else -> audClaim.toString() == expected
        }
    }

    fun parseRsaPublicPem(pem: String?): RSAPublicKey? {
        if (pem.isNullOrBlank()) return null
        return try {
            val stripped = pem
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replace("\r", "")
                .replace("\n", "")
                .trim()
            val encoded = Base64.getDecoder().decode(stripped)
            val kf = KeyFactory.getInstance("RSA")
            kf.generatePublic(X509EncodedKeySpec(encoded)) as RSAPublicKey
        } catch (e: Exception) {
            Log.e(TAG, "parseRsaPublicPem failed: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private fun loadAssetPublicKeyPem(context: Context): String? = try {
        context.assets.open("license_public.pem").bufferedReader().use { it.readText() }
    } catch (_: Exception) {
        null
    }
}
