package com.oai.geminilivetranslate.network

import android.webkit.CookieManager
import com.oai.geminilivetranslate.core.SessionLogger
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import java.security.MessageDigest
import java.util.UUID

/**
 * Resolves AI Studio web authentication headers (`Cookie`, fresh 3-part `SAPISIDHASH`
 * Authorization, `X-AIStudio-G1-Tier` via `GetAiStudioBenefitTier`) directly from
 * Android's `CookieManager`.
 */
internal object AiStudioSessionAuthProvider {
    private const val TAG = "AiStudioAuth"
    const val ORIGIN = "https://aistudio.google.com"
    const val REFERER = "https://aistudio.google.com/"
    private const val BENEFIT_TIER_URL =
        "https://alkalimakersuite-pa.clients6.google.com/\$rpc/google.internal.alkali.applications.makersuite.v1.MakerSuiteService/GetAiStudioBenefitTier"

    data class AuthSnapshot(
        val cookieHeader: String,
        val sapisid: String?,
        val sapisid1p: String?,
        val sapisid3p: String?,
        val apiKey: String,
        val waaApiKey: String = apiKey,
        val authUser: String,
        val visitId: String,
        val g1Tier: String?,
        val userAgent: String,
        val ext519733851Bin: String? = null,
    ) {
        /**
         * Generates a fresh 3-part `SAPISIDHASH` Authorization header with the current Unix
         * timestamp so long-running sessions and backchannel reconnects never send stale auth.
         */
        fun freshAuthorizationHeader(): String = buildSapisidAuthorization(
            sapisid = sapisid,
            sapisid1p = sapisid1p,
            sapisid3p = sapisid3p,
        )
    }

    data class CookieAudit(
        val rawHeader: String,
        val sapisid: String?,
        val sapisid1p: String?,
        val sapisid3p: String?,
        val totalCount: Int,
    )

    fun readCookiesForAiStudio(logger: SessionLogger): CookieAudit {
        val cm = CookieManager.getInstance()
        val fromAiStudio = runCatching { cm.getCookie(ORIGIN) }.getOrNull().orEmpty()
        val fromGoogle = runCatching { cm.getCookie("https://google.com") }.getOrNull().orEmpty()
        val merged = linkedMapOf<String, String>()
        parseCookieString(fromGoogle, merged)
        parseCookieString(fromAiStudio, merged)

        val sapisid = merged["SAPISID"]
        val sapisid1p = merged["__Secure-1PAPISID"]
        val sapisid3p = merged["__Secure-3PAPISID"]
        val header = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }

        logger.log(
            2,
            TAG,
            "COOKIE_AUDIT total=${merged.size} hasSAPISID=${!sapisid.isNullOrBlank()} " +
                "has1PAPISID=${!sapisid1p.isNullOrBlank()} has3PAPISID=${!sapisid3p.isNullOrBlank()} " +
                "has1PSID=${merged.containsKey("__Secure-1PSID")} has3PSID=${merged.containsKey("__Secure-3PSID")} " +
                "headerBytes=${header.length}",
        )
        return CookieAudit(
            rawHeader = header,
            sapisid = sapisid,
            sapisid1p = sapisid1p,
            sapisid3p = sapisid3p,
            totalCount = merged.size,
        )
    }

    internal fun parseCookieString(raw: String, out: MutableMap<String, String>) {
        if (raw.isBlank()) return
        raw.split(';').forEach { part ->
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                val name = trimmed.substring(0, eq).trim()
                val value = trimmed.substring(eq + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty()) {
                    out[name] = value
                }
            }
        }
    }

    fun buildSapisidAuthorization(
        sapisid: String?,
        sapisid1p: String?,
        sapisid3p: String?,
        origin: String = ORIGIN,
        unixSeconds: Long = System.currentTimeMillis() / 1000L,
    ): String {
        val tokens = mutableListOf<String>()
        if (!sapisid.isNullOrBlank()) {
            tokens.add("SAPISIDHASH ${unixSeconds}_${sha1LowerHex("$unixSeconds $sapisid $origin")}")
        }
        if (!sapisid1p.isNullOrBlank()) {
            tokens.add("SAPISID1PHASH ${unixSeconds}_${sha1LowerHex("$unixSeconds $sapisid1p $origin")}")
        }
        if (!sapisid3p.isNullOrBlank()) {
            tokens.add("SAPISID3PHASH ${unixSeconds}_${sha1LowerHex("$unixSeconds $sapisid3p $origin")}")
        }
        return tokens.joinToString(" ")
    }

    fun resolveBenefitTier(
        httpClient: OkHttpClient,
        cookieHeader: String,
        authorizationHeader: String,
        apiKey: String,
        authUser: String,
        visitId: String,
        userAgent: String,
        logger: SessionLogger,
    ): String? {
        val startedAt = System.currentTimeMillis()
        val request = Request.Builder()
            .url(BENEFIT_TIER_URL)
            .post("[]".toRequestBody("application/json+protobuf".toMediaType()))
            .header("Content-Type", "application/json+protobuf")
            .header("Authorization", authorizationHeader)
            .header("Cookie", cookieHeader)
            .header("Origin", ORIGIN)
            .header("Referer", REFERER)
            .header("User-Agent", userAgent)
            .header("X-Goog-Api-Key", apiKey)
            .header("X-Goog-AuthUser", authUser)
            .header("X-AIStudio-Visit-Id", visitId)
            .header("X-User-Agent", "grpc-web-javascript/0.1")
            .build()

        return runCatching {
            httpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val elapsed = System.currentTimeMillis() - startedAt
                if (!resp.isSuccessful) {
                    logger.log(
                        1,
                        TAG,
                        "BENEFIT_TIER_HTTP_FAIL status=${resp.code} ms=$elapsed body=${body.take(200)}",
                    )
                    return@use null
                }
                val tier = parseBenefitTierResponse(body)
                logger.log(
                    2,
                    TAG,
                    "BENEFIT_TIER_OK status=${resp.code} ms=$elapsed raw=${body.take(120)} resolvedTier=${tier ?: "NONE(Free/Plus)"}",
                )
                tier
            }
        }.onFailure { err ->
            logger.log(1, TAG, "BENEFIT_TIER_EXCEPTION ms=${System.currentTimeMillis() - startedAt}: ${err.message}", err)
        }.getOrNull()
    }

    internal fun parseBenefitTierResponse(rawBody: String): String? {
        val arr = runCatching { JSONArray(AiStudioBidiJspbCodec.normalizeSparseJson(rawBody.trim())) }.getOrNull()
            ?: return null
        if (arr.length() == 0 || arr.isNull(0)) return null
        return when (arr.optInt(0, 0)) {
            1 -> "TIER1"
            2 -> "TIER2"
            else -> null
        }
    }

    fun newVisitId(): String = UUID.randomUUID().toString()

    fun maskKey(key: String?): String {
        val k = key?.trim().orEmpty()
        if (k.length <= 10) return if (k.isEmpty()) "<empty>" else "*** (len=${k.length})"
        return "${k.take(6)}...${k.takeLast(4)} (len=${k.length})"
    }

    fun sha1LowerHex(input: String): String = digestLowerHex("SHA-1", input)

    fun sha256LowerHex(input: String): String = digestLowerHex("SHA-256", input)

    private fun digestLowerHex(algorithm: String, input: String): String {
        val bytes = MessageDigest.getInstance(algorithm).digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4])
            sb.append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    private const val HEX_CHARS = "0123456789abcdef"
}
