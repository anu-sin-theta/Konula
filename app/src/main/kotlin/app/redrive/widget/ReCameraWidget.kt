package app.redrive.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.redrive.R
import app.redrive.sync.CameraQueue

/** Home-screen "Konula Camera": one tap to shoot straight into the drive, with a live outbox count. */
class ReCameraWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) = update(ctx)

    companion object {
        private fun launch(ctx: Context, mode: String, code: Int): PendingIntent =
            PendingIntent.getActivity(
                ctx, code,
                Intent(ctx, CameraActivity::class.java)
                    .putExtra(CameraActivity.EXTRA_MODE, mode)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        fun update(ctx: Context) {
            val manager = AppWidgetManager.getInstance(ctx)
            val ids = manager.getAppWidgetIds(ComponentName(ctx, ReCameraWidget::class.java))
            if (ids.isEmpty()) return
            val waiting = CameraQueue.pending(ctx).size
            val title = android.text.SpannableString("Konula").apply {
                setSpan(android.text.style.ForegroundColorSpan(0xFFFFB27A.toInt()), 0, 2, 0) // the pixel "re", lifted for the blue card
            }
            val views = RemoteViews(ctx.packageName, R.layout.widget_recamera).apply {
                setTextViewText(R.id.title, title)
                setTextViewText(
                    R.id.status,
                    if (waiting == 0) "Tap to shoot · goes straight to your drive"
                    else "$waiting waiting · sends as soon as you're online",
                )
                val photo = launch(ctx, CameraActivity.MODE_PHOTO, 0)
                setOnClickPendingIntent(R.id.root, photo)
                setOnClickPendingIntent(R.id.shutter, photo)
                setOnClickPendingIntent(R.id.video, launch(ctx, CameraActivity.MODE_VIDEO, 1))
            }
            manager.updateAppWidget(ids, views)
        }
    }
}
