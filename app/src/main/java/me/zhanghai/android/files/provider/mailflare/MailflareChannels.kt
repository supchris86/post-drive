/*
 * Copyright (c) 2026 Post Drive contributors.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.provider.mailflare

import java.nio.channels.NonWritableChannelException
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.common.AbstractFileByteChannel
import me.zhanghai.android.files.provider.mailflare.client.DriveItem
import me.zhanghai.android.files.provider.mailflare.client.MailflareClient
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Reads a Drive file in ranges, so images, video and archives open without a full download. */
internal class MailflareReadChannel(private val path: MailflarePath, private val item: DriveItem) : AbstractFileByteChannel(false) {
    @Throws(IOException::class)
    override fun onRead(position: Long, size: Int): ByteBuffer = ByteBuffer.wrap(MailflareClient.readRange(path.authority, item.id, position, size))

    override fun onWrite(position: Long, source: ByteBuffer) = throw NonWritableChannelException()
    override fun onTruncate(size: Long) = throw NonWritableChannelException()
    override fun onSize(): Long = item.size
}

/**
 * Writing to Drive: the bytes go to a file on the phone first and are uploaded when writing is done (Drive has no
 * partial writes). An existing file of the same name is moved to Drive's trash once the new one is up.
 */
internal object MailflareUpload {
    fun tempFile(): File = File.createTempFile("upload", ".part", File(application.cacheDir, "mailflare").apply { mkdirs() })

    @Throws(IOException::class)
    fun commit(path: MailflarePath, temp: File) {
        try {
            val a = path.authority
            val names = path.driveNames
            val name = names.lastOrNull() ?: throw IOException("Can't write the top of Drive")
            val parentId = MailflareClient.folderId(a, names.dropLast(1))
            val old = MailflareClient.resolveOrNull(a, names)
            if (old != null && old.isFolder) throw IOException("$name is a folder")
            MailflareClient.upload(a, parentId, name, temp, MailflareClient.contentTypeFor(name))
            if (old != null) MailflareClient.trash(a, old)
        } finally {
            temp.delete()
        }
    }

    fun outputStream(path: MailflarePath): OutputStream {
        val temp = tempFile()
        return object : FileOutputStream(temp) {
            private var closed = false
            override fun close() {
                if (closed) return
                closed = true
                super.close()
                commit(path, temp)
            }
        }
    }
}

internal class MailflareWriteChannel(private val path: MailflarePath, isAppend: Boolean) : AbstractFileByteChannel(isAppend, shouldCancelRead = false) {
    private val temp = MailflareUpload.tempFile()
    private val file = RandomAccessFile(temp, "rw")

    @Throws(IOException::class)
    override fun onRead(position: Long, size: Int): ByteBuffer {
        val buf = ByteArray(size)
        file.seek(position)
        val n = file.read(buf).coerceAtLeast(0)
        return ByteBuffer.wrap(buf, 0, n).slice()
    }

    @Throws(IOException::class)
    override fun onWrite(position: Long, source: ByteBuffer) {
        file.seek(position)
        val n = source.remaining()
        file.write(source.array(), source.arrayOffset() + source.position(), n)
        source.position(source.position() + n)
    }

    @Throws(IOException::class)
    override fun onAppend(source: ByteBuffer) = onWrite(file.length(), source)

    @Throws(IOException::class)
    override fun onTruncate(size: Long) { file.setLength(size) }

    override fun onSize(): Long = file.length()

    @Throws(IOException::class)
    override fun onClose() {
        file.close()
        MailflareUpload.commit(path, temp)
    }
}
