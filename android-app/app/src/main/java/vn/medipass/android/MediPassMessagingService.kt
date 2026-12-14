package vn.medipass.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class MediPassMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        PushTokenWorker.enqueue(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        ensureChannel()
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(message.data["title"] ?: "MediPass")
            .setContentText(message.data["body"] ?: "Có cập nhật mới cần bạn xem trong ứng dụng.")
            .setContentIntent(pendingIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()
        if (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            NotificationManagerCompat.from(this).notify(message.messageId?.hashCode() ?: System.currentTimeMillis().toInt(), notification)
        }
        sendBroadcast(Intent(ACTION_MEDIPASS_PUSH).apply {
            setPackage(packageName)
            putExtra(EXTRA_KIND, message.data["kind"])
            putExtra(EXTRA_SHARE_ID, message.data["shareId"])
        })
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "MediPass updates", NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Private share and security updates."
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    companion object {
        private const val CHANNEL_ID = "medipass_updates"
        const val ACTION_MEDIPASS_PUSH = "vn.medipass.android.PUSH_UPDATE"
        const val EXTRA_KIND = "kind"
        const val EXTRA_SHARE_ID = "shareId"
    }
}
