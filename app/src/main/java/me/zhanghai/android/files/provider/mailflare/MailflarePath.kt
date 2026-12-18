/*
 * Copyright (c) 2026 Post Drive contributors. Based on Material Files' WebDavPath (c) Hai Zhang.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.provider.mailflare

import android.os.Parcel
import android.os.Parcelable
import java8.nio.file.FileSystem
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.ProviderMismatchException
import java8.nio.file.WatchEvent
import java8.nio.file.WatchKey
import java8.nio.file.WatchService
import me.zhanghai.android.files.provider.common.ByteString
import me.zhanghai.android.files.provider.common.ByteStringListPath
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.UriAuthority
import me.zhanghai.android.files.provider.mailflare.client.MailflareAuthority
import me.zhanghai.android.files.util.readParcelable
import java.io.File
import java.io.IOException

/** A path in a Mailflare Drive: "/" is the top of My Drive. */
internal class MailflarePath : ByteStringListPath<MailflarePath> {
    private val fileSystem: MailflareFileSystem

    constructor(fileSystem: MailflareFileSystem, path: ByteString) : super(MailflareFileSystem.SEPARATOR, path) {
        this.fileSystem = fileSystem
    }

    private constructor(fileSystem: MailflareFileSystem, absolute: Boolean, segments: List<ByteString>) :
        super(MailflareFileSystem.SEPARATOR, absolute, segments) {
        this.fileSystem = fileSystem
    }

    override fun isPathAbsolute(path: ByteString): Boolean = path.isNotEmpty() && path[0] == MailflareFileSystem.SEPARATOR

    override fun createPath(path: ByteString): MailflarePath = MailflarePath(fileSystem, path)

    override fun createPath(absolute: Boolean, segments: List<ByteString>): MailflarePath = MailflarePath(fileSystem, absolute, segments)

    override val uriScheme: String get() = MailflareFileSystemProvider.SCHEME

    override val uriAuthority: UriAuthority get() = fileSystem.authority.toUriAuthority()

    override val defaultDirectory: MailflarePath get() = fileSystem.rootDirectory

    override fun getFileSystem(): FileSystem = fileSystem

    override fun getRoot(): MailflarePath? = if (isAbsolute) fileSystem.rootDirectory else null

    @Throws(IOException::class)
    override fun toRealPath(vararg options: LinkOption): MailflarePath = this

    override fun toFile(): File = throw UnsupportedOperationException()

    @Throws(IOException::class)
    override fun register(watcher: WatchService, events: Array<WatchEvent.Kind<*>>, vararg modifiers: WatchEvent.Modifier): WatchKey {
        if (watcher !is LocalWatchService) throw ProviderMismatchException(watcher.toString())
        return watcher.register(this, events, *modifiers)
    }

    val authority: MailflareAuthority get() = fileSystem.authority

    /** The folder and file names from the top of My Drive. */
    val driveNames: List<String> get() = (0 until nameCount).map { getName(it).toString() }

    private constructor(source: Parcel) : super(source) {
        fileSystem = source.readParcelable()!!
    }

    override fun writeToParcel(dest: Parcel, flags: Int) {
        super.writeToParcel(dest, flags)
        dest.writeParcelable(fileSystem, flags)
    }

    companion object {
        @JvmField
        val CREATOR = object : Parcelable.Creator<MailflarePath> {
            override fun createFromParcel(source: Parcel): MailflarePath = MailflarePath(source)
            override fun newArray(size: Int): Array<MailflarePath?> = arrayOfNulls(size)
        }
    }
}

val Path.isMailflarePath: Boolean get() = this is MailflarePath
