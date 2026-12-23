/*
 * Copyright (c) 2026 Post Drive contributors.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.storage

import android.content.Context
import android.content.SharedPreferences
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.mailflare.client.MailflareAuthority
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

/**
 * Keeps each Mailflare Drive's sign-in in its own private preferences file, written at once, so a sign-in survives
 * the app closing even if the storage list (which holds the Drive's place in the side menu) can't be read back.
 * Mailflare itself keeps the session 30 days. On start, a signed-in Drive missing from the storage list is put back.
 */
object MailflareSessionStore {
    private const val PREFS = "mailflare_sessions"

    private val prefs: SharedPreferences
        get() = application.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(a: MailflareAuthority) = a.host.lowercase() + "|" + a.email.lowercase()

    fun save(a: MailflareAuthority, token: String) {
        prefs.edit().putString(key(a), token).commit()
    }

    fun token(a: MailflareAuthority): String? = prefs.getString(key(a), null)?.ifEmpty { null }

    fun remove(a: MailflareAuthority) {
        prefs.edit().remove(key(a)).commit()
    }

    /** Every signed-in Drive (host, email, token). */
    fun all(): List<Pair<MailflareAuthority, String>> = prefs.all.mapNotNull { (k, v) ->
        val token = (v as? String)?.ifEmpty { null } ?: return@mapNotNull null
        val host = k.substringBefore('|', "")
        val email = k.substringAfter('|', "")
        if (host.isEmpty() || email.isEmpty()) null else MailflareAuthority(host, email) to token
    }

    /** Puts back any signed-in Drive the storage list lost, and saves sessions only the storage list had. */
    fun heal() {
        val storages = Settings.STORAGES.valueCompat
        val drives = storages.filterIsInstance<MailflareDrive>()
        for (d in drives) if (token(d.authority) == null && d.session.isNotEmpty()) save(d.authority, d.session)
        for ((a, token) in all()) {
            if (drives.none { key(it.authority) == key(a) }) {
                Storages.addOrReplace(MailflareDrive(null, null, a, token))
                val index = Settings.STORAGES.valueCompat.indexOfFirst { it is MailflareDrive && key(it.authority) == key(a) }
                if (index > 0) Storages.move(index, 0)
            }
        }
    }

    /** The first signed-in Drive, for the widgets. */
    fun firstDrive(): MailflareDrive? = Settings.STORAGES.valueCompat.filterIsInstance<MailflareDrive>().firstOrNull()
}
