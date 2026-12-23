/*
 * Copyright (c) 2026 Post Drive contributors.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.widget

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.filelist.EXTRA_POST_DRIVE_ACTION
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.filelist.POST_DRIVE_ACTION_NEW_FOLDER
import me.zhanghai.android.files.filelist.POST_DRIVE_ACTION_SEARCH
import me.zhanghai.android.files.storage.MailflareDrive
import me.zhanghai.android.files.storage.MailflareSessionStore
import me.zhanghai.android.files.storage.MailflareSignInActivity
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.putArgs
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the Drive widgets' buttons do: open Drive (with search or New folder), upload files from the phone, or take a
 * photo, both into the top of My Drive (Material Files' copy job shows the progress). Shows nothing of its own.
 */
class DriveWidgetActivity : ComponentActivity() {
    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) finish() else upload(uris)
    }
    private var photo: File? = null
    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = photo
        if (taken && file != null && file.length() > 0) send(listOf(file)) else { file?.delete(); finish() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val drive = MailflareSessionStore.firstDrive()
        if (drive == null) {
            startActivity(MailflareSignInActivity::class.createIntent().putArgs(MailflareSignInActivity.Args()))
            finish(); return
        }
        when (intent.action) {
            DriveWidgetActions.SEARCH -> openDrive(drive, POST_DRIVE_ACTION_SEARCH)
            DriveWidgetActions.NEW_FOLDER -> openDrive(drive, POST_DRIVE_ACTION_NEW_FOLDER)
            DriveWidgetActions.UPLOAD -> pickFiles.launch(arrayOf("*/*"))
            DriveWidgetActions.CAMERA -> camera()
            DriveWidgetActions.OPEN_ITEM -> openItem(drive)
            else -> openDrive(drive, null)
        }
    }

    private fun openDrive(drive: MailflareDrive, action: String?, path: java8.nio.file.Path = drive.path) {
        val open = FileListActivity.createViewIntent(path)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (action != null) open.putExtra(EXTRA_POST_DRIVE_ACTION, action)
        startActivity(open)
        finish()
    }

    private fun openItem(drive: MailflareDrive) {
        val path = pathFromUri(intent.getStringExtra(DriveWidgetActions.EXTRA_PATH_URI))
        if (path == null) return openDrive(drive, null)
        if (intent.getBooleanExtra(DriveWidgetActions.EXTRA_IS_FOLDER, false)) return openDrive(drive, null, path)
        // A file opens in the app that handles its type, streamed from Drive; without one, its folder opens.
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(path.fileProviderUri, intent.getStringExtra(DriveWidgetActions.EXTRA_MIME) ?: "*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(view)
            finish()
        } catch (e: ActivityNotFoundException) {
            openDrive(drive, null)
        }
    }

    private fun camera() {
        val dir = File(cacheDir, "widget-camera").apply { mkdirs() }
        val name = "IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        val file = File(dir, name).apply { createNewFile() }
        photo = file
        try {
            takePhoto.launch(Paths.get(file.path).fileProviderUri)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.widget_no_camera, Toast.LENGTH_SHORT).show()
            file.delete(); finish()
        }
    }

    /** Copies the picked files into the app's cache under their own names, then uploads them. */
    private fun upload(uris: List<Uri>) {
        lifecycleScope.launch {
            val files = withContext(Dispatchers.IO) {
                val dir = File(cacheDir, "widget-upload/" + System.currentTimeMillis()).apply { mkdirs() }
                uris.mapIndexedNotNull { i, uri ->
                    runCatching {
                        val name = displayName(uri)?.replace('/', '_')?.ifBlank { null } ?: "file-${i + 1}"
                        val file = File(dir, name)
                        contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
                        file
                    }.getOrNull()
                }
            }
            if (files.isEmpty()) {
                Toast.makeText(this@DriveWidgetActivity, R.string.widget_upload_failed, Toast.LENGTH_SHORT).show()
                finish()
            } else send(files)
        }
    }

    private fun send(files: List<File>) {
        val drive = MailflareSessionStore.firstDrive() ?: return finish()
        FileJobService.copy(files.map { Paths.get(it.path) }, drive.path, applicationContext)
        Toast.makeText(
            this, resources.getQuantityString(R.plurals.widget_uploading, files.size, files.size), Toast.LENGTH_SHORT
        ).show()
        finish()
    }

    private fun displayName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
}
