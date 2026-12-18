/*
 * Copyright (c) 2026 Post Drive contributors
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.provider.mailflare.client

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.provider.common.UriAuthority
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.time.Instant
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/** A Mailflare Drive: the server's host and the account's email address. */
@Parcelize
data class MailflareAuthority(val host: String, val email: String) : Parcelable {
    fun toUriAuthority(): UriAuthority = UriAuthority(email, host, null)
    override fun toString(): String = "$email · $host"
}

/** Mailflare signed this app out (its session ended after 30 days, or was revoked). */
class MailflareSignedOutException(message: String) : IOException(message)

/** A file or folder in Mailflare Drive. */
data class DriveItem(
    val id: String,
    val name: String,
    val isFolder: Boolean,
    val size: Long,
    val contentType: String?,
    val parentId: String?,
    val updatedAt: Instant,
)

/**
 * Mailflare Drive's own API (the one its web app uses), with the signed-in session the storage keeps. Drive works by
 * item ids; paths are looked up folder by folder (each folder's listing is kept for a few seconds).
 */
object MailflareClient {
    /** The session token for a Drive (from its storage), or null when it needs a sign-in. */
    interface Sessions {
        fun token(authority: MailflareAuthority): String?
    }

    lateinit var sessions: Sessions

    private val json = "application/json".toMediaType()
    private val octet = "application/octet-stream".toMediaType()
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS)
        .build()

    private const val LISTING_TTL_MS = 4000L
    private class Listing(val at: Long, val items: List<DriveItem>)
    private val listings = HashMap<String, Listing>()

    private fun key(a: MailflareAuthority, folderId: String?) = "${a.host}|${a.email}|${folderId ?: ""}"

    fun forget(a: MailflareAuthority, folderId: String?) { synchronized(listings) { listings.remove(key(a, folderId)) } }
    fun forgetAll() { synchronized(listings) { listings.clear() } }

    private fun origin(a: MailflareAuthority): HttpUrl = "https://${a.host}/".toHttpUrl()

    private fun request(a: MailflareAuthority, path: String): Request.Builder {
        val token = sessions.token(a) ?: throw MailflareSignedOutException("Sign in to Mailflare Drive (${a.email}) again")
        return Request.Builder().url(origin(a).toString().trimEnd('/') + path)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .header("X-Time-Zone", TimeZone.getDefault().id)
    }

    private fun call(a: MailflareAuthority, req: Request, what: String): Response {
        val r = http.newCall(req).execute()
        if (r.code == 401) { r.close(); throw MailflareSignedOutException("Mailflare signed Post Drive out of ${a.email}. Sign in again.") }
        if (r.code == 404) { r.close(); throw FileNotFoundException(what) }
        if (r.code !in 200..299) {
            val msg = runCatching { JSONObject(r.body!!.string()).optString("error") }.getOrNull()?.ifEmpty { null }
            r.close()
            throw IOException(msg ?: "Mailflare Drive answered ${r.code} ($what)")
        }
        return r
    }

    private fun callJson(a: MailflareAuthority, req: Request, what: String): JSONObject =
        call(a, req, what).use { r -> r.body?.string().orEmpty().let { if (it.isBlank()) JSONObject() else JSONObject(it) } }

    private fun item(o: JSONObject): DriveItem = DriveItem(
        id = o.getString("id"),
        name = o.optString("name"),
        isFolder = o.optString("kind") == "folder",
        size = o.optLong("size", 0),
        contentType = o.optString("contentType").ifEmpty { null }.takeIf { !o.isNull("contentType") },
        parentId = o.optString("parentId").takeIf { !o.isNull("parentId") && it.isNotEmpty() },
        updatedAt = runCatching { Instant.parse(o.optString("updatedAt")) }.getOrDefault(Instant.EPOCH),
    )

    /** The items in a folder (null: the top of My Drive), without trashed ones. */
    @Throws(IOException::class)
    fun list(a: MailflareAuthority, folderId: String?): List<DriveItem> {
        val k = key(a, folderId)
        synchronized(listings) { listings[k]?.takeIf { System.currentTimeMillis() - it.at < LISTING_TTL_MS }?.let { return it.items } }
        val query = if (folderId == null) "" else "?parent=" + java.net.URLEncoder.encode(folderId, "UTF-8")
        val o = callJson(a, request(a, "/api/drive/items$query").get().build(), "folder")
        val arr = o.optJSONArray("items") ?: JSONArray()
        val items = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.takeIf { it.isNull("trashedAt") || it.optString("trashedAt").isEmpty() }?.let(::item) }
        synchronized(listings) { listings[k] = Listing(System.currentTimeMillis(), items) }
        return items
    }

    /** The item at a path ("/" is My Drive's top, which has no item: null). Throws FileNotFoundException. */
    @Throws(IOException::class)
    fun resolve(a: MailflareAuthority, segments: List<String>): DriveItem? {
        var current: DriveItem? = null
        for (name in segments) {
            if (current != null && !current.isFolder) throw FileNotFoundException(segments.joinToString("/"))
            current = list(a, current?.id).firstOrNull { it.name == name } ?: throw FileNotFoundException(segments.joinToString("/"))
        }
        return current
    }

    fun resolveOrNull(a: MailflareAuthority, segments: List<String>): DriveItem? =
        try { resolve(a, segments) } catch (e: FileNotFoundException) { null }

    /** The folder id for a path (null for the top). Throws when it isn't a folder. */
    @Throws(IOException::class)
    fun folderId(a: MailflareAuthority, segments: List<String>): String? {
        if (segments.isEmpty()) return null
        val it = resolve(a, segments)!!
        if (!it.isFolder) throw IOException("Not a folder: ${segments.joinToString("/")}")
        return it.id
    }

    @Throws(IOException::class)
    fun createFolder(a: MailflareAuthority, parentId: String?, name: String): DriveItem {
        val body = JSONObject().put("name", name).put("parentId", parentId ?: JSONObject.NULL)
        val o = callJson(a, request(a, "/api/drive/items").post(body.toString().toRequestBody(json)).build(), name)
        forget(a, parentId)
        return item(o.getJSONObject("item"))
    }

    @Throws(IOException::class)
    fun download(a: MailflareAuthority, id: String): InputStream {
        val r = call(a, request(a, "/api/drive/items/" + enc(id) + "/content").get().build(), id)
        return r.body!!.byteStream()
    }

    /** Bytes from [position] (up to [size]); empty at or past the end. */
    @Throws(IOException::class)
    fun readRange(a: MailflareAuthority, id: String, position: Long, size: Int): ByteArray {
        val req = request(a, "/api/drive/items/" + enc(id) + "/content").header("Range", "bytes=$position-${position + size - 1}").get().build()
        val r = http.newCall(req).execute()
        r.use {
            if (it.code == 416) return ByteArray(0)
            if (it.code == 401) throw MailflareSignedOutException("Mailflare signed Post Drive out of ${a.email}. Sign in again.")
            if (it.code !in 200..299) throw IOException("Mailflare Drive answered ${it.code}")
            val stream = it.body!!.byteStream()
            if (it.code == 200 && position > 0) stream.skip(position)
            val out = ByteArray(size)
            var n = 0
            while (n < size) { val got = stream.read(out, n, size - n); if (got < 0) break; n += got }
            return if (n == size) out else out.copyOf(n)
        }
    }

    /**
     * Uploads [file] as [name] into [parentId], in parts as Mailflare's web app does (an interrupted upload of the same
     * file picks up where it stopped). Returns the new item.
     */
    @Throws(IOException::class)
    fun upload(a: MailflareAuthority, parentId: String?, name: String, file: File, contentType: String?, progress: (Long) -> Unit = {}): DriveItem {
        val size = file.length()
        val type = contentType ?: "application/octet-stream"
        val start = JSONObject().put("name", name).put("size", size).put("contentType", type)
            .put("parentId", parentId ?: JSONObject.NULL).put("fingerprint", "${file.lastModified()}-$size".take(100))
        val s = callJson(a, request(a, "/api/drive/upload").post(start.toString().toRequestBody(json)).build(), name)
        if (s.optBoolean("complete")) { forget(a, parentId); return item(s.getJSONObject("item")) }
        val id = s.getString("id")
        val partSize = s.getLong("partSize")
        val parts = s.getInt("parts")
        val stored = s.optJSONArray("uploaded")?.let { arr -> (0 until arr.length()).map { arr.getInt(it) }.toSet() }.orEmpty()
        var sent = 0L
        RandomAccessFile(file, "r").use { raf ->
            for (index in 0 until parts) {
                val offset = index * partSize
                val length = minOf(partSize, size - offset)
                if ((index + 1) in stored) { sent += length; progress(sent); continue }
                val body = object : RequestBody() {
                    override fun contentType() = octet
                    override fun contentLength() = length
                    override fun writeTo(sink: BufferedSink) {
                        val buf = ByteArray(64 * 1024)
                        raf.seek(offset)
                        var left = length
                        while (left > 0) {
                            val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) break
                            sink.write(buf, 0, n); left -= n
                        }
                    }
                }
                var attempt = 0
                while (true) {
                    try {
                        call(a, request(a, "/api/drive/upload/" + enc(id) + "?part=${index + 1}").put(body).build(), name).close()
                        break
                    } catch (e: MailflareSignedOutException) { throw e
                    } catch (e: IOException) {
                        if (++attempt >= 4) throw e
                        Thread.sleep(1000L shl (attempt - 1))
                    }
                }
                sent += length
                progress(sent)
            }
        }
        val done = callJson(a, request(a, "/api/drive/upload/" + enc(id)).post(ByteArray(0).toRequestBody(null)).build(), name)
        forget(a, parentId)
        return item(done.getJSONObject("item"))
    }

    @Throws(IOException::class)
    fun rename(a: MailflareAuthority, it: DriveItem, name: String): DriveItem {
        val o = callJson(a, request(a, "/api/drive/items/" + enc(it.id)).patch(JSONObject().put("name", name).toString().toRequestBody(json)).build(), it.name)
        forget(a, it.parentId)
        return item(o.getJSONObject("item"))
    }

    @Throws(IOException::class)
    fun move(a: MailflareAuthority, it: DriveItem, parentId: String?) {
        val body = JSONObject().put("action", "move").put("ids", JSONArray().put(it.id)).put("parentId", parentId ?: JSONObject.NULL)
        callJson(a, request(a, "/api/drive/items/bulk").post(body.toString().toRequestBody(json)).build(), it.name)
        forget(a, it.parentId); forget(a, parentId)
    }

    /** Moves an item to Mailflare Drive's trash (it can be restored there for 30 days). */
    @Throws(IOException::class)
    fun trash(a: MailflareAuthority, it: DriveItem) {
        callJson(a, request(a, "/api/drive/items/" + enc(it.id)).patch(JSONObject().put("trashed", true).toString().toRequestBody(json)).build(), it.name)
        forget(a, it.parentId)
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** A guess at a file's type from its name, for uploads. */
    fun contentTypeFor(name: String): String? {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return null
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    }

}
