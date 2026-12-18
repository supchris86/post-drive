/*
 * Copyright (c) 2026 Post Drive contributors. Based on Material Files' WebDavCopyMove (c) Hai Zhang.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.provider.mailflare

import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.StandardCopyOption
import me.zhanghai.android.files.provider.common.CopyOptions
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.mailflare.client.MailflareClient
import java.io.IOException

internal object MailflareCopyMove {
    @Throws(IOException::class)
    fun copy(source: MailflarePath, target: MailflarePath, options: CopyOptions) {
        if (options.atomicMove) throw UnsupportedOperationException(StandardCopyOption.ATOMIC_MOVE.toString())
        val from = MailflareClient.resolve(source.authority, source.driveNames) ?: throw IOException("Can't copy the top of Drive")
        val existing = MailflareClient.resolveOrNull(target.authority, target.driveNames)
        if (existing != null) {
            if (source == target) { options.progressListener?.invoke(from.size); return }
            if (!options.replaceExisting) throw FileAlreadyExistsException(source.toString(), target.toString(), null)
        }
        if (from.isFolder) {
            if (existing != null) MailflareClient.trash(target.authority, existing)
            val parent = MailflareClient.folderId(target.authority, target.driveNames.dropLast(1))
            MailflareClient.createFolder(target.authority, parent, target.driveNames.last())
            options.progressListener?.invoke(0)
            return
        }
        MailflareClient.download(source.authority, from.id).use { input ->
            MailflareUpload.outputStream(target).use { output ->
                input.copyTo(output, options.progressIntervalMillis, options.progressListener)
            }
        }
    }

    @Throws(IOException::class)
    fun move(source: MailflarePath, target: MailflarePath, options: CopyOptions) {
        if (source.authority != target.authority) throw UnsupportedOperationException("Moving between Drives")
        val a = source.authority
        val item = MailflareClient.resolve(a, source.driveNames) ?: throw IOException("Can't move the top of Drive")
        if (source == target) { options.progressListener?.invoke(item.size); return }
        val existing = MailflareClient.resolveOrNull(a, target.driveNames)
        if (existing != null) {
            if (!options.replaceExisting) throw FileAlreadyExistsException(source.toString(), target.toString(), null)
            MailflareClient.trash(a, existing)
        }
        val newParent = MailflareClient.folderId(a, target.driveNames.dropLast(1))
        var moved = item
        if (newParent != item.parentId) {
            MailflareClient.move(a, item, newParent)
            moved = item.copy(parentId = newParent)
        }
        val newName = target.driveNames.last()
        if (newName != item.name) MailflareClient.rename(a, moved, newName)
        options.progressListener?.invoke(item.size)
    }
}
