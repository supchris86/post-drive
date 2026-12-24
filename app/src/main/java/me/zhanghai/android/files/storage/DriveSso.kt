/*
 * Copyright (c) 2026 Post Drive contributors.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.storage

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.provider.mailflare.client.MailflareClient
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.putArgs
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * "Sign in with Mailflare" for Post Drive: one tap through Post (when Post is signed in with Mailflare), or
 * Mailflare's approval page in the browser, which sends a one-time code back to com.post.drive:/sso. The code
 * and this app's PKCE verifier are traded at /api/auth/sso/token for a Mailflare session of Post Drive's own.
 * Works for passkey-only accounts too, since the browser does the signing in.
 */
object DriveSso {
    data class Result(val host: String, val email: String, val session: String)
    class Failure(message: String) : Exception(message)

    private const val CLIENT_ID = "post-drive"
    private const val REDIRECT = "com.post.drive:/sso"
    private val PROVIDER: Uri = Uri.parse("content://com.post.email.sso")
    private const val PREFS = "drive_sso_pending"

    /** The browser's answer, handed over by [ReturnActivity]. */
    val incoming = MutableStateFlow<Uri?>(null)

    private fun deviceName() = "Post Drive on ${Build.MODEL}".take(100)

    private fun verifier(): String {
        val b = ByteArray(48).also { SecureRandom().nextBytes(it) }
        return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun challenge(v: String): String =
        Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(v.toByteArray()), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    /** Whether Post is installed and signed in with Mailflare. */
    suspend fun postSignedIn(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        runCatching { ctx.contentResolver.call(PROVIDER, "status", null, null)?.getBoolean("signedIn") == true }.getOrDefault(false)
    }

    suspend fun viaPost(ctx: Context): Result = withContext(Dispatchers.IO) {
        val v = verifier()
        val extras = Bundle().apply { putString("codeChallenge", challenge(v)); putString("deviceName", deviceName()) }
        val r = runCatching { ctx.contentResolver.call(PROVIDER, "grant", null, extras) }.getOrNull()
            ?: throw Failure("Post couldn't sign Drive in. Open Post, make sure it's signed in with Mailflare, and try again.")
        val host = Uri.parse(r.getString("origin").orEmpty()).host ?: throw Failure("Post didn't say which Mailflare to use.")
        exchange(host, r.getString("code").orEmpty(), v)
    }

    fun begin(ctx: Context, host: String) {
        val v = verifier()
        val state = verifier().take(24)
        ctx.getSharedPreferences(PREFS, 0).edit().putString("verifier", v).putString("state", state).putString("host", host).apply()
        val url = Uri.Builder().scheme("https").authority(host).path("/api/auth/sso/approve")
            .appendQueryParameter("client_id", CLIENT_ID)
            .appendQueryParameter("redirect_uri", REDIRECT)
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", challenge(v))
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("device_name", deviceName())
            .build()
        ctx.startActivity(Intent(Intent.ACTION_VIEW, url))
    }

    suspend fun finish(ctx: Context, uri: Uri): Result = withContext(Dispatchers.IO) {
        val prefs = ctx.getSharedPreferences(PREFS, 0)
        val v = prefs.getString("verifier", null)
        val state = prefs.getString("state", null)
        val host = prefs.getString("host", null)
        prefs.edit().clear().apply()
        if (uri.getQueryParameter("error") != null) throw Failure("Sign-in was cancelled.")
        if (v == null || host == null || state == null || uri.getQueryParameter("state") != state) throw Failure("That sign-in had expired. Try again.")
        exchange(host, uri.getQueryParameter("code").orEmpty(), v)
    }

    private fun exchange(host: String, code: String, verifier: String): Result {
        val body = JSONObject().put("code", code).put("codeVerifier", verifier).put("clientId", CLIENT_ID).put("redirectUri", REDIRECT)
        val req = Request.Builder().url("https://$host/api/auth/sso/token")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val (status, json) = try {
            MailflareClient.http.newCall(req).execute().use { r -> r.code to runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrDefault(JSONObject()) }
        } catch (e: Exception) {
            throw Failure("Couldn't reach Mailflare at $host.")
        }
        if (status == 404) throw Failure("This Mailflare doesn't have Sign in with Mailflare yet. Sign in with your password instead.")
        val session = json.optString("session")
        if (status != 200 || session.isEmpty()) throw Failure(json.optString("error").ifEmpty { "Mailflare turned down the sign-in ($status)." })
        return Result(host, json.optString("email").lowercase(), session)
    }

    /** Receives com.post.drive:/sso from the browser and hands it to the sign-in screen. */
    class ReturnActivity : Activity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val uri = intent?.data
            if (uri != null && uri.scheme == "com.post.drive" && uri.path == "/sso") {
                incoming.value = uri
                startActivity(MailflareSignInActivity::class.createIntent().putArgs(MailflareSignInActivity.Args())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            finish()
        }
    }
}
