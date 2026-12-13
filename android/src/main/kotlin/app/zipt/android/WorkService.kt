package app.zipt.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Serviço em primeiro plano enquanto há uma extração/compactação: mantém o processo vivo
 * com o app em segundo plano e mostra o progresso na notificação.
 */
class WorkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Zipt"
        val progress = intent?.getIntExtra(EXTRA_PROGRESS, -1) ?: -1
        val n = progressNotification(this, title, progress)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ID_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(ID_PROGRESS, n)
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL_PROGRESS = "progresso"
        private const val CHANNEL_DONE = "concluidas"
        private const val ID_PROGRESS = 1
        private const val ID_DONE = 2
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PROGRESS = "progress"

        private fun channels(ctx: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_PROGRESS, "Tarefas em andamento", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Tarefas concluídas", NotificationManager.IMPORTANCE_DEFAULT))
        }

        private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun progressNotification(ctx: Context, title: String, progress: Int): Notification {
            channels(ctx)
            return Notification.Builder(ctx, CHANNEL_PROGRESS)
                .setSmallIcon(R.drawable.ic_stat_zipt)
                .setContentTitle(title)
                .setContentText(if (progress >= 0) "$progress%" else "Processando…")
                .setProgress(100, progress.coerceAtLeast(0), progress < 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp(ctx))
                .build()
        }

        fun start(ctx: Context, title: String) {
            runCatching {
                ctx.startForegroundService(Intent(ctx, WorkService::class.java).putExtra(EXTRA_TITLE, title))
            }
        }

        fun progress(ctx: Context, title: String, fraction: Float?) {
            runCatching {
                channels(ctx)
                ctx.getSystemService(NotificationManager::class.java)
                    .notify(ID_PROGRESS, progressNotification(ctx, title, fraction?.let { (it * 100).toInt() } ?: -1))
            }
        }

        fun finish(ctx: Context, title: String, message: String, success: Boolean, notify: Boolean) {
            runCatching { ctx.stopService(Intent(ctx, WorkService::class.java)) }
            val nm = ctx.getSystemService(NotificationManager::class.java)
            runCatching { nm.cancel(ID_PROGRESS) }
            if (!notify) return
            runCatching {
                channels(ctx)
                nm.notify(
                    ID_DONE,
                    Notification.Builder(ctx, CHANNEL_DONE)
                        .setSmallIcon(R.drawable.ic_stat_zipt)
                        .setContentTitle(if (success) title else "Falhou: $title")
                        .setContentText(message)
                        .setStyle(Notification.BigTextStyle().bigText(message))
                        .setAutoCancel(true)
                        .setContentIntent(openApp(ctx))
                        .build(),
                )
            }
        }
    }
}
