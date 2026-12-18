/*
 * Copyright (c) 2026 Post Drive contributors. Based on Material Files' WebDavFileSystem (c) Hai Zhang.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.provider.mailflare

import android.os.Parcel
import android.os.Parcelable
import java8.nio.file.FileStore
import java8.nio.file.FileSystem
import java8.nio.file.Path
import java8.nio.file.PathMatcher
import java8.nio.file.WatchService
import java8.nio.file.attribute.UserPrincipalLookupService
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.provider.common.ByteString
import me.zhanghai.android.files.provider.common.ByteStringBuilder
import me.zhanghai.android.files.provider.common.ByteStringListPathCreator
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.toByteString
import me.zhanghai.android.files.provider.mailflare.client.MailflareAuthority
import me.zhanghai.android.files.util.readParcelable
import java.io.IOException

internal class MailflareFileSystem(
    private val provider: MailflareFileSystemProvider,
    val authority: MailflareAuthority
) : FileSystem(), ByteStringListPathCreator, Parcelable {
    val rootDirectory = MailflarePath(this, SEPARATOR_BYTE_STRING)

    private val lock = Any()
    private var isOpen = true

    override fun provider(): FileSystemProvider = provider

    override fun close() {
        synchronized(lock) {
            if (!isOpen) return
            provider.removeFileSystem(this)
            isOpen = false
        }
    }

    override fun isOpen(): Boolean = synchronized(lock) { isOpen }
    override fun isReadOnly(): Boolean = false
    override fun getSeparator(): String = SEPARATOR_STRING
    override fun getRootDirectories(): Iterable<Path> = listOf(rootDirectory)
    override fun getFileStores(): Iterable<FileStore> = throw UnsupportedOperationException()
    override fun supportedFileAttributeViews(): Set<String> = MailflareFileAttributeView.SUPPORTED_NAMES

    override fun getPath(first: String, vararg more: String): MailflarePath {
        val path = ByteStringBuilder(first.toByteString()).apply { more.forEach { append(SEPARATOR).append(it.toByteString()) } }.toByteString()
        return MailflarePath(this, path)
    }

    override fun getPath(first: ByteString, vararg more: ByteString): MailflarePath {
        val path = ByteStringBuilder(first).apply { more.forEach { append(SEPARATOR).append(it) } }.toByteString()
        return MailflarePath(this, path)
    }

    override fun getPathMatcher(syntaxAndPattern: String): PathMatcher = throw UnsupportedOperationException()
    override fun getUserPrincipalLookupService(): UserPrincipalLookupService = throw UnsupportedOperationException()

    @Throws(IOException::class)
    override fun newWatchService(): WatchService = LocalWatchService()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        return authority == (other as MailflareFileSystem).authority
    }

    override fun hashCode(): Int = authority.hashCode()
    override fun describeContents(): Int = 0
    override fun writeToParcel(dest: Parcel, flags: Int) { dest.writeParcelable(authority, flags) }

    companion object {
        const val SEPARATOR = '/'.code.toByte()
        private val SEPARATOR_BYTE_STRING = SEPARATOR.toByteString()
        private const val SEPARATOR_STRING = "/"

        @JvmField
        val CREATOR = object : Parcelable.Creator<MailflareFileSystem> {
            override fun createFromParcel(source: Parcel): MailflareFileSystem =
                MailflareFileSystemProvider.getOrNewFileSystem(source.readParcelable<MailflareAuthority>()!!)
            override fun newArray(size: Int): Array<MailflareFileSystem?> = arrayOfNulls(size)
        }
    }
}
