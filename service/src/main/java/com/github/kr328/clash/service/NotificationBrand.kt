package com.github.kr328.clash.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

/** Small icons are tinted by Android. Supply the original colour artwork separately
 * for surfaces that show a large icon. Do not rely on a launcher icon from an OEM cache. */
fun NotificationCompat.Builder.withClashIcon(context: Context): NotificationCompat.Builder {
    setSmallIcon(R.drawable.ic_logo_service)
    NotificationArt.bitmap(context)?.let { setLargeIcon(it) }
    return this
}

internal object NotificationArt {
    private var cached: Bitmap? = null

    @Synchronized
    fun bitmap(context: Context): Bitmap? {
        val size = (48f * context.resources.displayMetrics.density).roundToInt().coerceIn(48, 192)
        cached?.takeIf { it.width == size }?.let { return it }
        val icon = ContextCompat.getDrawable(context, R.drawable.ic_cmfa_notification_cat) ?: return null
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
            icon.setBounds(0, 0, size, size)
            icon.draw(Canvas(it))
            cached = it
        }
    }
}
