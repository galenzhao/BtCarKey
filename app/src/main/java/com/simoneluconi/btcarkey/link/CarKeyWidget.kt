package com.simoneluconi.btcarkey.link

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.simoneluconi.btcarkey.BtCarKeyApp
import com.simoneluconi.btcarkey.R

/**
 * Home-screen lock and unlock for the selected car. No periodic refresh: the name changes when
 * the driver picks another car, and the status line changes when a command runs.
 */
class CarKeyWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        update(context, manager, ids)
    }

    companion object {
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, CarKeyWidget::class.java))
            if (ids.isEmpty()) return
            update(context, manager, ids)
        }

        private fun update(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val app = context.applicationContext as BtCarKeyApp
            val name = app.store.selected.value?.let { app.store.device(it)?.name }?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.shortcut_no_car)
            val status = ShortcutFeedback.text
            val views = RemoteViews(context.packageName, R.layout.car_key_widget).apply {
                setTextViewText(R.id.widget_name, name)
                setTextViewText(R.id.widget_status, status.orEmpty())
                setViewVisibility(R.id.widget_status, if (status.isNullOrBlank()) View.GONE else View.VISIBLE)
                setOnClickPendingIntent(R.id.widget_unlock, command(context, QuickCommandService.ACTION_UNLOCK, 1))
                setOnClickPendingIntent(R.id.widget_lock, command(context, QuickCommandService.ACTION_LOCK, 2))
            }
            manager.updateAppWidget(ids, views)
        }

        private fun command(context: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getForegroundService(
                context, code, QuickCommandService.intent(context, action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}
