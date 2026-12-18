/*
 * Copyright (c) 2026 Post Drive contributors.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.provider.mailflare.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Signing in to Mailflare with the account's email and password (and an authenticator code when the account has a
 * second factor), the way Mailflare's own web app does. Drive needs this signed-in session; Mailflare ends it after
 * 30 days. The password isn't kept.
 */
object MailflareSignIn {
    sealed interface Step {
        data class Session(val token: String) : Step
        data class NeedsCode(val challengeToken: String) : Step
        data class Failed(val message: String) : Step
    }

    private val json = "application/json; charset=utf-8".toMediaType()

    private fun post(host: String, path: String, body: JSONObject, bearer: String? = null): Pair<Int, JSONObject> {
        val req = Request.Builder().url("https://$host$path").post(body.toString().toRequestBody(json)).header("Accept", "application/json")
        bearer?.let { req.header("Authorization", "Bearer $it") }
        MailflareClient.http.newCall(req.build()).execute().use { r ->
            return r.code to runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrDefault(JSONObject())
        }
    }

    private fun explain(code: Int, body: JSONObject): String = when (body.optString("code")) {
        "invalid_credentials" -> "That email and password didn't match."
        "code_mismatch" -> "That code didn't match. Wait for the next one and try again."
        "rate_limited" -> "Too many tries. Wait a minute and try again."
        "account_disabled" -> "This Mailflare account is turned off."
        "verification_failed" -> "This server asks for a browser check at sign-in, which the app can't do."
        "verification_required" -> "This account signs in with a passkey, which the app can't use."
        "passkey_expired" -> "The sign-in took too long. Start again."
        else -> body.optString("error").ifEmpty { null }?.let { "Mailflare: $it" } ?: "Couldn't sign in (HTTP $code)."
    }

    suspend fun signIn(host: String, email: String, password: String): Step = withContext(Dispatchers.IO) {
        runCatching {
            val (code, body) = post(host, "/api/auth/login", JSONObject().put("email", email.trim()).put("password", password))
            when {
                code == 200 && body.optBoolean("mfaRequired") -> {
                    val methods = body.optJSONArray("methods") ?: JSONArray()
                    if ((0 until methods.length()).none { methods.optString(it) in setOf("totp", "recovery") })
                        Step.Failed("This account signs in with a passkey, which the app can't use.")
                    else Step.NeedsCode(body.getString("challengeToken"))
                }
                code == 200 && body.optString("token").isNotEmpty() -> Step.Session(body.getString("token"))
                code == 404 -> Step.Failed("No Mailflare found at $host. Check the server.")
                else -> Step.Failed(explain(code, body))
            }
        }.getOrElse { Step.Failed("Couldn't reach $host: ${it.message}") }
    }

    suspend fun verify(host: String, challengeToken: String, code: String): Step = withContext(Dispatchers.IO) {
        runCatching {
            val (status, body) = post(host, "/api/auth/mfa/verify", JSONObject().put("challengeToken", challengeToken).put("code", code.trim().replace(" ", "")))
            if (status == 200 && body.optString("token").isNotEmpty()) Step.Session(body.getString("token")) else Step.Failed(explain(status, body))
        }.getOrElse { Step.Failed("Couldn't reach $host: ${it.message}") }
    }

    suspend fun signOut(host: String, token: String) = withContext(Dispatchers.IO) {
        runCatching { post(host, "/api/auth/logout", JSONObject(), bearer = token) }
    }
}
