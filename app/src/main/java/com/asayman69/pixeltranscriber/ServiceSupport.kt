package com.asayman69.pixeltranscriber

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Shared notification/foreground-service helpers for the two detached
 * jobs. Both services use the dataSync foreground-service type (appropriate
 * for long file downloads/processing); on Android 14+ that type and the
 * FOREGROUND_SERVICE_DATA_SYNC permission are required and are declared in
 * the manifest.
 */
object ServiceSupport {
    const val CHANNEL_DOWNLOADS = "downloads"
    const val CHANNEL_TRANSCRIPTION = "transcription"
    const val NOTIFICATION_DOWNLOAD = 1001
    const val NOTIFICATION_TRANSCRIPTION = 1002
    const val EXTRA_ID = "id"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_DOWNLOADS, "Model downloads", NotificationManager.IMPORTANCE_LOW)
            )
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_TRANSCRIPTION, "Transcription", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun manager(context: Context): NotificationManager? =
        context.getSystemService(NotificationManager::class.java)

    fun post(context: Context, id: Int, notification: Notification) {
        manager(context)?.notify(id, notification)
    }

    private fun openAppIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun cancelIntent(context: Context, jobId: String): PendingIntent =
        PendingIntent.getService(
            context,
            1,
            Intent(context, TranscriptionService::class.java)
                .setAction(TranscriptionService.ACTION_CANCEL)
                .putExtra(EXTRA_ID, jobId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun startForegroundCompat(service: Service, id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            service.startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            service.startForeground(id, notification)
        }
    }

    fun transcriptionProgress(
        context: Context,
        inputName: String,
        text: String,
        current: Int,
        max: Int,
        cancelId: String?,
    ): Notification {
        ensureChannels(context)
        val builder = NotificationCompat.Builder(context, CHANNEL_TRANSCRIPTION)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Transcribing $inputName")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent(context))
        if (max > 0) builder.setProgress(max, current, false)
        if (cancelId != null) {
            builder.addAction(0, "Cancel", cancelIntent(context, cancelId))
        }
        return builder.build()
    }

    fun transcriptionDone(context: Context, title: String, text: String) {
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_TRANSCRIPTION)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
            .addAction(0, "View result", openAppIntent(context))
            .build()
        manager(context)?.notify(NOTIFICATION_TRANSCRIPTION, notification)
    }

    fun downloadProgress(
        context: Context,
        modelName: String,
        text: String,
        current: Long,
        total: Long,
    ): Notification {
        ensureChannels(context)
        val builder = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading $modelName")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent(context))
        if (total > 0) builder.setProgress(total.toInt(), current.toInt(), false)
        return builder.build()
    }

    fun downloadDone(context: Context, modelName: String) {
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Model downloaded")
            .setContentText("$modelName is ready to use.")
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
            .addAction(0, "Open app", openAppIntent(context))
            .build()
        manager(context)?.notify(NOTIFICATION_DOWNLOAD, notification)
    }

    fun downloadError(context: Context, modelName: String, error: String) {
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Download failed")
            .setContentText("$modelName: $error")
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
            .build()
        manager(context)?.notify(NOTIFICATION_DOWNLOAD, notification)
    }

    fun busy(context: Context, message: String): Notification {
        ensureChannels(context)
        return NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Another job is running")
            .setContentText(message)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
            .build()
    }
}