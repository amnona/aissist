package com.aissist.work

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.aissist.MainActivity
import com.aissist.R
import com.aissist.data.Digest

object Notifications {
    private const val DIGEST_CHANNEL = "digest"
    private const val WORK_CHANNEL = "work"
    private const val DIGEST_ID = 1001
    const val WORK_ID = 1002
    private const val ACCENT = 0xFFFFB347.toInt()

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(DIGEST_CHANNEL, context.getString(R.string.channel_digest), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = context.getString(R.string.channel_digest_desc) },
        )
        nm.createNotificationChannel(
            NotificationChannel(WORK_CHANNEL, context.getString(R.string.channel_work), NotificationManager.IMPORTANCE_LOW)
                .apply { description = context.getString(R.string.channel_work_desc); setShowBadge(false) },
        )
    }

    fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openApp(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** Shown while a digest is being prepared in the foreground. */
    fun working(context: Context): Notification =
        NotificationCompat.Builder(context, WORK_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_aissist)
            .setColor(ACCENT)
            .setContentTitle("Preparing your heads-up…")
            .setContentText("Reading your sources and asking the model")
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openApp(context))
            .build()

    @SuppressLint("MissingPermission")
    fun showDigest(context: Context, digest: Digest): Boolean {
        if (!canNotify(context)) return false
        val title = if (digest.nItems == 1) "1 new thing for you today" else "${digest.nItems} new things for you today"
        val text = digest.headline ?: "Your daily heads-up is ready"
        val notification = NotificationCompat.Builder(context, DIGEST_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_aissist)
            .setColor(ACCENT)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(DIGEST_ID, notification)
            true
        } catch (e: SecurityException) {
            false
        }
    }
}
