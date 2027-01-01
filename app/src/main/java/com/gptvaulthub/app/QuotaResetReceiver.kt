package com.gptvaulthub.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class QuotaResetReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val label = intent.getStringExtra(EXTRA_LABEL) ?: "Akun"
        val accountId = intent.getLongExtra(EXTRA_ACCOUNT_ID, 0L)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Reset Kuota GPT Vault Hub", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }

        val appIcon = context.resources.getIdentifier("ic_launcher", "drawable", context.packageName)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(if (appIcon != 0) appIcon else android.R.drawable.ic_popup_reminder)
            .setContentTitle("Kuota $label sudah pulih")
            .setContentText("Akun $label siap digunakan lagi.")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)

        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
            builder.setContentIntent(PendingIntent.getActivity(context, accountId.toInt(), launch, FLAGS))
        }

        runCatching { manager.notify(accountId.toInt(), builder.build()) }
    }

    companion object {
        private const val CHANNEL_ID = "gpt_vault_quota"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_ACCOUNT_ID = "accountId"
        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        private fun pending(context: Context, accountId: Long, label: String): PendingIntent {
            val intent = Intent(context, QuotaResetReceiver::class.java)
                .putExtra(EXTRA_LABEL, label)
                .putExtra(EXTRA_ACCOUNT_ID, accountId)
            return PendingIntent.getBroadcast(context, accountId.toInt(), intent, FLAGS)
        }

        fun schedule(context: Context, accountId: Long, label: String, resetTs: Long) {
            if (resetTs <= System.currentTimeMillis()) {
                cancel(context, accountId)
                return
            }
            val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val operation = pending(context, accountId, label)
            val exactAllowed = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
            if (exactAllowed) {
                try {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, resetTs, operation)
                    return
                } catch (_: SecurityException) {
                    // Izin dicabut di antara pengecekan dan penjadwalan: pakai alarm tidak presisi.
                }
            }
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, resetTs, operation)
        }

        fun cancel(context: Context, accountId: Long) {
            val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val operation = pending(context, accountId, "")
            alarms.cancel(operation)
            operation.cancel()
        }
    }
}
