package com.payment.smsforwarder.util

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.payment.smsforwarder.R
import com.payment.smsforwarder.data.database.FormSubmissionEntity
import com.payment.smsforwarder.data.model.AttachmentItem
import com.payment.smsforwarder.ui.events.EventsActivity
import com.payment.smsforwarder.ui.inbox.SubmissionDetailActivity

object InboxNotifier {

    fun notifyNewSubmission(context: Context, submission: FormSubmissionEntity) {
        if (!canPostNotifications(context)) return

        val openIntent = Intent(context, SubmissionDetailActivity::class.java).apply {
            putExtra(SubmissionDetailActivity.EXTRA_SUBMISSION_ID, submission.id)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pending = PendingIntent.getActivity(
            context,
            submission.id.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val attachments = AttachmentItem.parseList(submission.attachmentsJson)
        val attTag = when (attachments.size) {
            0 -> ""
            1 -> " · 📎 1 file"
            else -> " · 📎 ${attachments.size} files"
        }
        val title = "New Submission · ${submission.formName}$attTag"
        val summary = "${submission.senderName}: ${submission.subject.ifBlank { submission.message }}".take(160)
        val expanded = buildString {
            appendLine("From: ${submission.senderName}")
            submission.senderEmail?.takeIf { it.isNotBlank() }?.let { appendLine("Email: $it") }
            submission.senderPhone?.takeIf { it.isNotBlank() }?.let { appendLine("Phone: $it") }
            if (attachments.isNotEmpty()) {
                appendLine("Attachments: ${attachments.joinToString(", ") { it.name }}")
            }
            append(submission.message.take(350))
        }

        val notification = NotificationCompat.Builder(context, AppConstants.NOTIFICATION_CHANNEL_INBOX)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expanded))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()

        NotificationManagerCompat.from(context).notify(
            2000 + (submission.id.hashCode() and 0x0FFF),
            notification
        )
    }

    fun notifyPaymentDeliveryFailed(context: Context, provider: String, transactionId: String, error: String) {
        if (!canPostNotifications(context)) return

        val openIntent = Intent(context, EventsActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context,
            transactionId.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, AppConstants.NOTIFICATION_CHANNEL_PAYMENTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Webhook delivery failed (${provider.uppercase()})")
            .setContentText("Trx $transactionId: ${error.take(100)}")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()

        NotificationManagerCompat.from(context).notify(
            4000 + (transactionId.hashCode() and 0x0FFF),
            notification
        )
    }

    private fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }
}
