/*
 * Copyright (c) 2026 Post Drive contributors.
 * Licensed under the GNU General Public License v3.0; see LICENSE.
 */

package me.zhanghai.android.files.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeTypeOrNull
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.file.iconRes
import me.zhanghai.android.files.provider.mailflare.client.DriveItem
import me.zhanghai.android.files.provider.mailflare.client.MailflareClient
import me.zhanghai.android.files.storage.MailflareSessionStore
import java.net.URI
import java.text.DateFormat
import java.util.Date

/** The actions a widget button starts (handled by [DriveWidgetActivity]). */
object DriveWidgetActions {
    const val OPEN = "com.post.drive.widget.OPEN"
    const val SEARCH = "com.post.drive.widget.SEARCH"
    const val UPLOAD = "com.post.drive.widget.UPLOAD"
    const val CAMERA = "com.post.drive.widget.CAMERA"
    const val NEW_FOLDER = "com.post.drive.widget.NEW_FOLDER"
    const val OPEN_ITEM = "com.post.drive.widget.OPEN_ITEM"
    const val EXTRA_PATH_URI = "com.post.drive.widget.extra.PATH_URI"
    const val EXTRA_IS_FOLDER = "com.post.drive.widget.extra.IS_FOLDER"
    const val EXTRA_MIME = "com.post.drive.widget.extra.MIME"

    private val buttons = listOf(
        R.id.action_open to OPEN, R.id.action_search to SEARCH, R.id.action_upload to UPLOAD,
        R.id.action_camera to CAMERA, R.id.action_new_folder to NEW_FOLDER,
    )

    fun pending(context: Context, action: String, code: Int): PendingIntent =
        PendingIntent.getActivity(
            context, code,
            Intent(context, DriveWidgetActivity::class.java).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /** Every button the layout has goes to its action. */
    fun bindButtons(context: Context, views: RemoteViews) {
        buttons.forEachIndexed { i, (id, action) -> views.setOnClickPendingIntent(id, pending(context, action, 100 + i)) }
    }
}

/** A widget made of buttons only. */
abstract class DriveButtonsWidget(private val layout: Int) : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) {
            val views = RemoteViews(context.packageName, layout)
            DriveWidgetActions.bindButtons(context, views)
            manager.updateAppWidget(id, views)
        }
    }
}

/** Quick actions (2×2): Drive in the middle, four actions around it. */
class DriveQuickWidget : DriveButtonsWidget(R.layout.widget_drive_quick)

/** Shortcut bar (4×1). */
class DriveBarWidget : DriveButtonsWidget(R.layout.widget_drive_bar)

/** Shortcuts (4×2) with a header. */
class DriveGridWidget : DriveButtonsWidget(R.layout.widget_drive_grid)

/** Recent files: the newest files and folders at the top of My Drive. */
class DriveRecentWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) {
            val views = RemoteViews(context.packageName, R.layout.widget_drive_recent)
            DriveWidgetActions.bindButtons(context, views)
            val service = Intent(context, DriveRecentService::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            service.data = Uri.parse(service.toUri(Intent.URI_INTENT_SCHEME))
            views.setRemoteAdapter(R.id.list, service)
            views.setEmptyView(R.id.list, R.id.empty)
            val template = PendingIntent.getActivity(
                context, 200,
                Intent(context, DriveWidgetActivity::class.java).setAction(DriveWidgetActions.OPEN_ITEM)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            )
            views.setPendingIntentTemplate(R.id.list, template)
            manager.updateAppWidget(id, views)
        }
        manager.notifyAppWidgetViewDataChanged(ids, R.id.list)
    }

    companion object {
        /** Reloads every Recent files widget (after a sign-in or an upload). */
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, DriveRecentWidget::class.java))
            if (ids.isNotEmpty()) manager.notifyAppWidgetViewDataChanged(ids, R.id.list)
        }
    }
}

class DriveRecentService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Factory(applicationContext)

    private class Factory(private val context: Context) : RemoteViewsFactory {
        private var items: List<DriveItem> = emptyList()
        private var root: java8.nio.file.Path? = null

        override fun onCreate() {}
        override fun onDestroy() {}
        override fun getCount() = items.size
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 1
        override fun getItemId(position: Int) = items.getOrNull(position)?.id?.hashCode()?.toLong() ?: position.toLong()
        override fun hasStableIds() = true

        override fun onDataSetChanged() {
            val drive = MailflareSessionStore.firstDrive()
            if (drive == null) { items = emptyList(); root = null; return }
            items = try {
                MailflareClient.forget(drive.authority, null)
                MailflareClient.list(drive.authority, null).sortedByDescending { it.updatedAt }.take(12)
            } catch (e: Exception) {
                emptyList()
            }
            root = try { drive.path } catch (e: Exception) { null }
        }

        override fun getViewAt(position: Int): RemoteViews {
            val item = items[position]
            val views = RemoteViews(context.packageName, R.layout.widget_drive_recent_item)
            views.setTextViewText(R.id.name, item.name)
            val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(item.updatedAt.toEpochMilli()))
            views.setTextViewText(
                R.id.subtitle,
                context.getString(if (item.isFolder) R.string.widget_folder_modified else R.string.widget_file_modified, date)
            )
            val mime = if (item.isFolder) MimeType.DIRECTORY
                else item.contentType?.asMimeTypeOrNull() ?: MimeType.guessFromPath(item.name)
            views.setImageViewResource(R.id.icon, mime.iconRes)
            val path = root?.resolve(item.name)
            val fill = Intent()
                .putExtra(DriveWidgetActions.EXTRA_PATH_URI, path?.toUri()?.toString())
                .putExtra(DriveWidgetActions.EXTRA_IS_FOLDER, item.isFolder)
                .putExtra(DriveWidgetActions.EXTRA_MIME, mime.value)
            views.setOnClickFillInIntent(R.id.item, fill)
            return views
        }
    }
}

internal fun pathFromUri(uri: String?): java8.nio.file.Path? =
    uri?.let { runCatching { Paths.get(URI(it)) }.getOrNull() }
