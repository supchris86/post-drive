/*
 * Copyright (c) 2026 Post Drive contributors.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.storage

import android.os.Bundle
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.MaterialColors
import android.graphics.Path
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.PathShape
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.star
import androidx.graphics.shapes.toPath
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.MailflareSignInActivityBinding
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.provider.mailflare.client.MailflareAuthority
import me.zhanghai.android.files.provider.mailflare.client.MailflareClient
import me.zhanghai.android.files.provider.mailflare.client.MailflareSignIn
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.valueCompat

/**
 * Signing in to Mailflare Drive (or again, once Mailflare ends the 30-day session): email, server (guessed from the
 * address as mail.<domain>), password, and an authenticator code when the account asks for one.
 */
class MailflareSignInActivity : AppActivity() {
    private val args by args<Args>()
    private lateinit var binding: MailflareSignInActivityBinding
    private var challenge: String? = null
    private var serverEdited = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = MailflareSignInActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.title = getString(R.string.mailflare_drive)

        // Material 3 Expressive's 9-sided cookie behind the Drive icon.
        val cookie = RoundedPolygon.star(9, radius = 50f, innerRadius = 42f, rounding = CornerRounding(12f),
            centerX = 50f, centerY = 50f).toPath(Path())
        val shape = ShapeDrawable(PathShape(cookie, 100f, 100f))
        shape.paint.color = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorPrimaryContainer)
        binding.badge.background = shape

        val existing = args.drive
        if (existing != null) {
            binding.emailEdit.setText(existing.authority.email)
            binding.serverEdit.setText(existing.authority.host)
            serverEdited = true
            binding.title.setText(R.string.mailflare_sign_in_again_title)
            binding.removeButton.isVisible = true
            binding.removeButton.setOnClickListener {
                lifecycleScope.launch { MailflareSignIn.signOut(existing.authority.host, existing.session) }
                Storages.remove(existing)
                MailflareSessionStore.remove(existing.authority)
                MailflareClient.forgetAll()
                finish()
            }
        }
        binding.emailEdit.doAfterTextChanged { e ->
            if (!serverEdited) {
                val domain = e?.toString()?.substringAfter('@', "")?.trim().orEmpty()
                binding.serverEdit.setText(if (domain.contains('.')) "mail.$domain" else "")
            }
        }
        binding.serverEdit.setOnKeyListener { _, _, _ -> serverEdited = true; false }
        binding.signInButton.setOnClickListener { signIn() }

        // Sign in with Mailflare: through Post (one tap), or approve in the browser.
        lifecycleScope.launch { binding.ssoPostButton.isVisible = DriveSso.postSignedIn(this@MailflareSignInActivity) }
        binding.ssoPostButton.setOnClickListener { sso { DriveSso.viaPost(this@MailflareSignInActivity) } }
        binding.ssoButton.setOnClickListener {
            val host = host()
            if (!host.contains('.')) show(getString(R.string.mailflare_need_email))
            else { show(null); DriveSso.begin(this, host) }
        }
        lifecycleScope.launch {
            DriveSso.incoming.collect { uri -> if (uri != null) { DriveSso.incoming.value = null; sso { DriveSso.finish(this@MailflareSignInActivity, uri) } } }
        }
    }

    private fun sso(get: suspend () -> DriveSso.Result) {
        show(null); busy(true)
        lifecycleScope.launch {
            try {
                val r = get()
                done(MailflareAuthority(r.host, r.email), r.session)
            } catch (e: DriveSso.Failure) {
                show(e.message)
            } finally { busy(false) }
        }
    }

    private fun host(): String = binding.serverEdit.text.toString().trim()
        .removePrefix("https://").removePrefix("http://").substringBefore('/').lowercase()

    private fun show(problem: String?) {
        binding.problem.text = problem
        binding.problem.isVisible = problem != null
    }

    private fun busy(on: Boolean) {
        binding.progress.isVisible = on
        binding.signInButton.isEnabled = !on
        binding.ssoButton.isEnabled = !on
        binding.ssoPostButton.isEnabled = !on
    }

    private fun signIn() {
        val email = binding.emailEdit.text.toString().trim()
        val password = binding.passwordEdit.text.toString()
        val host = host()
        val code = binding.codeEdit.text.toString().trim()
        when {
            !email.contains('@') -> return show(getString(R.string.mailflare_need_email))
            !host.contains('.') -> return show(getString(R.string.mailflare_need_server))
            password.isEmpty() -> return show(getString(R.string.mailflare_need_password))
            challenge != null && code.length < 6 -> return show(getString(R.string.mailflare_need_code))
        }
        show(null); busy(true)
        lifecycleScope.launch {
            val ch = challenge
            val step = if (ch == null) MailflareSignIn.signIn(host, email, password) else MailflareSignIn.verify(host, ch, code)
            busy(false)
            when (step) {
                is MailflareSignIn.Step.Session -> done(MailflareAuthority(host, email.lowercase()), step.token)
                is MailflareSignIn.Step.NeedsCode -> {
                    challenge = step.challengeToken
                    binding.codeLayout.isVisible = true
                    binding.codeEdit.requestFocus()
                    binding.signInButton.setText(R.string.mailflare_continue)
                }
                is MailflareSignIn.Step.Failed -> {
                    challenge = null
                    binding.codeLayout.isVisible = false
                    binding.signInButton.setText(R.string.mailflare_sign_in)
                    show(step.message)
                }
            }
        }
    }

    private fun done(authority: MailflareAuthority, token: String) {
        val old = args.drive ?: Settings.STORAGES.valueCompat.firstOrNull { it is MailflareDrive && it.authority == authority } as MailflareDrive?
        val drive = MailflareDrive(old?.id, old?.customName, authority, token)
        MailflareSessionStore.save(authority, token)
        me.zhanghai.android.files.widget.DriveRecentWidget.refresh(this)
        Storages.addOrReplace(drive)
        // Mailflare Drive first in the side menu.
        val index = Settings.STORAGES.valueCompat.indexOfFirst { it.id == drive.id }
        if (index > 0) Storages.move(index, 0)
        MailflareClient.forgetAll()
        startActivity(FileListActivity.createViewIntent(drive.path))
        finish()
    }

    @Parcelize
    class Args(val drive: MailflareDrive? = null) : ParcelableArgs
}
