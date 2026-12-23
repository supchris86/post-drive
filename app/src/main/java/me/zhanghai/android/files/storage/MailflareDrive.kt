/*
 * Copyright (c) 2026 Post Drive contributors.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.storage

import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.mailflare.client.MailflareAuthority
import me.zhanghai.android.files.provider.mailflare.client.MailflareClient
import me.zhanghai.android.files.provider.mailflare.createMailflareRootPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.valueCompat
import kotlin.random.Random

/** Your Mailflare Drive, signed in with the account's email and password (Mailflare keeps the session 30 days). */
@Parcelize
class MailflareDrive(
    override val id: Long,
    override val customName: String?,
    val authority: MailflareAuthority,
    val session: String,
    val signedInAt: Long,
) : Storage() {
    constructor(id: Long?, customName: String?, authority: MailflareAuthority, session: String) :
        this(id ?: Random.nextLong(), customName, authority, session, System.currentTimeMillis())

    override val iconRes: Int
        @DrawableRes
        get() = R.drawable.mailflare_drive_icon_white_24dp

    override fun getDefaultName(context: Context): String = context.getString(R.string.mailflare_drive)

    override val description: String
        get() = authority.email

    override val path: Path
        get() = authority.createMailflareRootPath()

    override fun createEditIntent(): Intent =
        MailflareSignInActivity::class.createIntent().putArgs(MailflareSignInActivity.Args(this))
}

/** The session for each Drive, from its storage. */
object MailflareDriveSessions : MailflareClient.Sessions {
    override fun token(authority: MailflareAuthority): String? =
        MailflareSessionStore.token(authority)
            ?: Settings.STORAGES.valueCompat.firstOrNull {
                it is MailflareDrive && it.authority.host.equals(authority.host, true) &&
                    it.authority.email.equals(authority.email, true)
            }?.let { (it as MailflareDrive).session }?.ifEmpty { null }
}
