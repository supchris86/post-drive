/*
 * Copyright (c) 2026 Post Drive contributors. Based on Material Files' WebDavFileSystemProvider (c) Hai Zhang.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.provider.mailflare

import java8.nio.channels.FileChannel
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.AccessMode
import java8.nio.file.CopyOption
import java8.nio.file.DirectoryStream
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileStore
import java8.nio.file.FileSystem
import java8.nio.file.FileSystemAlreadyExistsException
import java8.nio.file.FileSystemNotFoundException
import java8.nio.file.LinkOption
import java8.nio.file.NoSuchFileException
import java8.nio.file.OpenOption
import java8.nio.file.Path
import java8.nio.file.ProviderMismatchException
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileAttribute
import java8.nio.file.attribute.FileAttributeView
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.provider.common.PathListDirectoryStream
import me.zhanghai.android.files.provider.common.PathObservable
import me.zhanghai.android.files.provider.common.PathObservableProvider
import me.zhanghai.android.files.provider.common.Searchable
import me.zhanghai.android.files.provider.common.WalkFileTreeSearchable
import me.zhanghai.android.files.provider.common.WatchServicePathObservable
import me.zhanghai.android.files.provider.common.decodedPathByteString
import me.zhanghai.android.files.provider.common.toAccessModes
import me.zhanghai.android.files.provider.common.toByteString
import me.zhanghai.android.files.provider.common.toCopyOptions
import me.zhanghai.android.files.provider.common.toOpenOptions
import me.zhanghai.android.files.provider.mailflare.client.MailflareAuthority
import me.zhanghai.android.files.provider.mailflare.client.MailflareClient
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI

/**
 * Mailflare Drive as a file system (mailflare://you%40example.com@mail.example.com/Folder/File), so every part of
 * Material Files (browsing, opening, copying, archives, the image viewer, sharing) works on it.
 */
object MailflareFileSystemProvider : FileSystemProvider(), PathObservableProvider, Searchable {
    const val SCHEME = "mailflare"
    private val HIDDEN_FILE_NAME_PREFIX = ".".toByteString()
    private val fileSystems = mutableMapOf<MailflareAuthority, MailflareFileSystem>()
    private val lock = Any()

    override fun getScheme(): String = SCHEME

    override fun newFileSystem(uri: URI, env: Map<String, *>): FileSystem {
        val authority = uri.mailflareAuthority
        synchronized(lock) {
            if (fileSystems[authority] != null) throw FileSystemAlreadyExistsException(authority.toString())
            return newFileSystemLocked(authority)
        }
    }

    internal fun getOrNewFileSystem(authority: MailflareAuthority): MailflareFileSystem =
        synchronized(lock) { fileSystems[authority] ?: newFileSystemLocked(authority) }

    private fun newFileSystemLocked(authority: MailflareAuthority): MailflareFileSystem =
        MailflareFileSystem(this, authority).also { fileSystems[authority] = it }

    override fun getFileSystem(uri: URI): FileSystem {
        val authority = uri.mailflareAuthority
        return synchronized(lock) { fileSystems[authority] } ?: throw FileSystemNotFoundException(authority.toString())
    }

    internal fun removeFileSystem(fileSystem: MailflareFileSystem) {
        synchronized(lock) { fileSystems.remove(fileSystem.authority) }
    }

    override fun getPath(uri: URI): Path {
        val path = uri.decodedPathByteString ?: throw IllegalArgumentException("URI must have a path")
        return getOrNewFileSystem(uri.mailflareAuthority).getPath(path)
    }

    private val URI.mailflareAuthority: MailflareAuthority
        get() {
            require(scheme == SCHEME) { "URI scheme $scheme must be $SCHEME" }
            return MailflareAuthority(host, userInfo.orEmpty())
        }

    private fun Path.mf(): MailflarePath = this as? MailflarePath ?: throw ProviderMismatchException(toString())

    @Throws(IOException::class)
    private fun <T> io(path: Path, block: () -> T): T = try {
        block()
    } catch (e: FileNotFoundException) {
        throw NoSuchFileException(path.toString())
    }

    @Throws(IOException::class)
    override fun newInputStream(file: Path, vararg options: OpenOption): InputStream {
        val p = file.mf()
        val o = options.toOpenOptions()
        if (o.write || o.append) throw UnsupportedOperationException(StandardOpenOption.WRITE.toString())
        return io(p) {
            val item = MailflareClient.resolve(p.authority, p.driveNames) ?: throw FileNotFoundException(p.toString())
            if (item.isFolder) throw IOException("${item.name} is a folder")
            MailflareClient.download(p.authority, item.id)
        }
    }

    @Throws(IOException::class)
    override fun newOutputStream(file: Path, vararg options: OpenOption): OutputStream {
        val p = file.mf()
        val set = mutableSetOf(*options)
        if (set.isEmpty()) { set += StandardOpenOption.CREATE; set += StandardOpenOption.TRUNCATE_EXISTING }
        set += StandardOpenOption.WRITE
        val o = set.toOpenOptions()
        if (o.append) throw UnsupportedOperationException(StandardOpenOption.APPEND.toString())
        return io(p) {
            val existing = MailflareClient.resolveOrNull(p.authority, p.driveNames)
            if (o.createNew && existing != null) throw FileAlreadyExistsException(p.toString())
            if (!(o.create || o.createNew) && existing == null) throw NoSuchFileException(p.toString())
            MailflareUpload.outputStream(p)
        }
    }

    override fun newFileChannel(file: Path, options: Set<OpenOption>, vararg attributes: FileAttribute<*>): FileChannel {
        file.mf()
        throw UnsupportedOperationException()
    }

    @Throws(IOException::class)
    override fun newByteChannel(file: Path, options: Set<OpenOption>, vararg attributes: FileAttribute<*>): SeekableByteChannel {
        val p = file.mf()
        val o = options.toOpenOptions()
        if (attributes.isNotEmpty()) throw UnsupportedOperationException(attributes.contentToString())
        return io(p) {
            val existing = MailflareClient.resolveOrNull(p.authority, p.driveNames)
            if (o.write || o.append) {
                if (o.createNew && existing != null) throw FileAlreadyExistsException(p.toString())
                if (!(o.create || o.createNew) && existing == null) throw NoSuchFileException(p.toString())
                if (existing != null && !o.truncateExisting) throw UnsupportedOperationException("Missing ${StandardOpenOption.TRUNCATE_EXISTING}")
                MailflareWriteChannel(p, o.append)
            } else {
                val item = existing ?: throw NoSuchFileException(p.toString())
                if (item.isFolder) throw IOException("${item.name} is a folder")
                MailflareReadChannel(p, item)
            }
        }
    }

    @Throws(IOException::class)
    override fun newDirectoryStream(directory: Path, filter: DirectoryStream.Filter<in Path>): DirectoryStream<Path> {
        val p = directory.mf()
        val paths: List<Path> = io(p) {
            val folder = MailflareClient.folderId(p.authority, p.driveNames)
            MailflareClient.list(p.authority, folder).map { p.resolve(it.name) }
        }
        return PathListDirectoryStream(paths, filter)
    }

    @Throws(IOException::class)
    override fun createDirectory(directory: Path, vararg attributes: FileAttribute<*>) {
        val p = directory.mf()
        if (attributes.isNotEmpty()) throw UnsupportedOperationException(attributes.contentToString())
        io(p) {
            val name = p.driveNames.lastOrNull() ?: throw FileAlreadyExistsException(p.toString())
            if (MailflareClient.resolveOrNull(p.authority, p.driveNames) != null) throw FileAlreadyExistsException(p.toString())
            MailflareClient.createFolder(p.authority, MailflareClient.folderId(p.authority, p.driveNames.dropLast(1)), name)
        }
    }

    override fun createSymbolicLink(link: Path, target: Path, vararg attributes: FileAttribute<*>) = throw UnsupportedOperationException()
    override fun createLink(link: Path, existing: Path) = throw UnsupportedOperationException()

    /** Deleting moves to Mailflare Drive's trash, where it can be restored for 30 days. */
    @Throws(IOException::class)
    override fun delete(path: Path) {
        val p = path.mf()
        io(p) {
            val item = MailflareClient.resolve(p.authority, p.driveNames) ?: throw IOException("Can't delete the top of Drive")
            MailflareClient.trash(p.authority, item)
        }
    }

    override fun readSymbolicLink(link: Path): Path = throw UnsupportedOperationException()

    @Throws(IOException::class)
    override fun copy(source: Path, target: Path, vararg options: CopyOption) {
        val s = source.mf(); val t = target.mf()
        io(s) { MailflareCopyMove.copy(s, t, options.toCopyOptions()) }
    }

    @Throws(IOException::class)
    override fun move(source: Path, target: Path, vararg options: CopyOption) {
        val s = source.mf(); val t = target.mf()
        io(s) { MailflareCopyMove.move(s, t, options.toCopyOptions()) }
    }

    override fun isSameFile(path: Path, path2: Path): Boolean = path.mf() == path2

    override fun isHidden(path: Path): Boolean = path.mf().fileNameByteString?.startsWith(HIDDEN_FILE_NAME_PREFIX) ?: false

    override fun getFileStore(path: Path): FileStore = throw UnsupportedOperationException()

    @Throws(IOException::class)
    override fun checkAccess(path: Path, vararg modes: AccessMode) {
        val p = path.mf()
        if (modes.toAccessModes().execute) throw UnsupportedOperationException(AccessMode.EXECUTE.toString())
        io(p) { MailflareClient.resolve(p.authority, p.driveNames) }
    }

    override fun <V : FileAttributeView> getFileAttributeView(path: Path, type: Class<V>, vararg options: LinkOption): V? {
        if (!type.isAssignableFrom(MailflareFileAttributeView::class.java)) return null
        @Suppress("UNCHECKED_CAST")
        return MailflareFileAttributeView(path.mf()) as V
    }

    @Throws(IOException::class)
    override fun <A : BasicFileAttributes> readAttributes(path: Path, type: Class<A>, vararg options: LinkOption): A {
        if (!type.isAssignableFrom(BasicFileAttributes::class.java)) throw UnsupportedOperationException(type.toString())
        val p = path.mf()
        @Suppress("UNCHECKED_CAST")
        return io(p) { MailflareFileAttributeView(p).readAttributes() } as A
    }

    override fun readAttributes(path: Path, attributes: String, vararg options: LinkOption): Map<String, Any> = throw UnsupportedOperationException()
    override fun setAttribute(path: Path, attribute: String, value: Any, vararg options: LinkOption) = throw UnsupportedOperationException()

    @Throws(IOException::class)
    override fun observe(path: Path, intervalMillis: Long): PathObservable = WatchServicePathObservable(path.mf(), intervalMillis)

    @Throws(IOException::class)
    override fun search(directory: Path, query: String, intervalMillis: Long, listener: (List<Path>) -> Unit) {
        WalkFileTreeSearchable.search(directory.mf(), query, intervalMillis, listener)
    }
}

/** The top of a Mailflare Drive. */
fun MailflareAuthority.createMailflareRootPath(): Path = MailflareFileSystemProvider.getOrNewFileSystem(this).rootDirectory
