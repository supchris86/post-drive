/*
 * Copyright (c) 2026 Post Drive contributors. Based on Material Files' WebDavFileAttributes (c) Hai Zhang.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.provider.mailflare

import android.os.Parcelable
import java8.nio.file.attribute.BasicFileAttributeView
import java8.nio.file.attribute.FileTime
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.provider.common.AbstractBasicFileAttributes
import me.zhanghai.android.files.provider.common.BasicFileType
import me.zhanghai.android.files.provider.common.FileTimeParceler
import me.zhanghai.android.files.provider.mailflare.client.DriveItem
import me.zhanghai.android.files.provider.mailflare.client.MailflareClient
import java.io.IOException
import java.time.Instant

@Parcelize
internal data class MailflareFileAttributes(
    override val lastModifiedTime: @WriteWith<FileTimeParceler> FileTime,
    override val lastAccessTime: @WriteWith<FileTimeParceler> FileTime,
    override val creationTime: @WriteWith<FileTimeParceler> FileTime,
    override val type: BasicFileType,
    override val size: Long,
    override val fileKey: Parcelable
) : AbstractBasicFileAttributes() {
    companion object {
        fun from(item: DriveItem?, path: MailflarePath): MailflareFileAttributes {
            val time = FileTime.from(item?.updatedAt ?: Instant.EPOCH)
            val type = if (item == null || item.isFolder) BasicFileType.DIRECTORY else BasicFileType.REGULAR_FILE
            return MailflareFileAttributes(time, time, time, type, item?.size ?: 0L, path)
        }
    }
}

internal class MailflareFileAttributeView(private val path: MailflarePath) : BasicFileAttributeView {
    override fun name(): String = NAME

    @Throws(IOException::class)
    override fun readAttributes(): MailflareFileAttributes {
        val item = MailflareClient.resolve(path.authority, path.driveNames)
        return MailflareFileAttributes.from(item, path)
    }

    /** Drive keeps its own times; copies just don't carry them over. */
    override fun setTimes(lastModifiedTime: FileTime?, lastAccessTime: FileTime?, createTime: FileTime?) {}

    companion object {
        private val NAME = MailflareFileSystemProvider.SCHEME
        val SUPPORTED_NAMES = setOf("basic", NAME)
    }
}
