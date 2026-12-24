package com.payment.smsforwarder

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.payment.smsforwarder.data.database.AppDatabase
import com.payment.smsforwarder.data.model.ConnectionStateStore
import com.payment.smsforwarder.data.prefs.SecureSettings
import com.payment.smsforwarder.data.repository.FormSubmissionRepository
import com.payment.smsforwarder.data.repository.PaymentEventRepository
import com.payment.smsforwarder.network.InboxClient
import com.payment.smsforwarder.network.WebhookClient
import com.payment.smsforwarder.service.GatewayForegroundService
import com.payment.smsforwarder.util.AppConstants
import com.payment.smsforwarder.util.DeviceIdProvider
import com.payment.smsforwarder.worker.DeliveryScheduler

class GatewayApp : Application() {

    lateinit var database: AppDatabase
        private set
    lateinit var repository: PaymentEventRepository
        private set
    lateinit var inboxRepository: FormSubmissionRepository
        private set
    lateinit var secureSettings: SecureSettings
        private set
    lateinit var connectionState: ConnectionStateStore
        private set
    lateinit var webhookClient: WebhookClient
        private set
    lateinit var inboxClient: InboxClient
        private set
    lateinit var deviceId: String
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this

        secureSettings = SecureSettings(this)
        connectionState = ConnectionStateStore(secureSettings)
        deviceId = DeviceIdProvider.getDeviceId(this)
        database = AppDatabase.getInstance(this)
        repository = PaymentEventRepository(database.paymentEventDao())
        inboxRepository = FormSubmissionRepository(database.formSubmissionDao())
        webhookClient = WebhookClient(secureSettings, connectionState)
        inboxClient = InboxClient(secureSettings, connectionState)

        createNotificationChannels()
        DeliveryScheduler.ensurePeriodicRetry(this)
        DeliveryScheduler.ensurePeriodicInboxSync(this)

        if (secureSettings.foregroundServiceEnabled &&
            (secureSettings.isConfigured() || secureSettings.isWebInboxConfigured())
        ) {
            GatewayForegroundService.start(this)
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)

            val serviceChannel = NotificationChannel(
                AppConstants.NOTIFICATION_CHANNEL_ID,
                getString(R.string.foreground_service_title),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.foreground_service_desc)
            }

            val inboxChannel = NotificationChannel(
                AppConstants.NOTIFICATION_CHANNEL_INBOX,
                getString(R.string.channel_web_inbox_title),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.channel_web_inbox_desc)
                enableVibration(true)
            }

            val paymentChannel = NotificationChannel(
                AppConstants.NOTIFICATION_CHANNEL_PAYMENTS,
                getString(R.string.channel_payment_alerts_title),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.channel_payment_alerts_desc)
            }

            manager.createNotificationChannel(serviceChannel)
            manager.createNotificationChannel(inboxChannel)
            manager.createNotificationChannel(paymentChannel)
        }
    }

    companion object {
        lateinit var instance: GatewayApp
            private set
    }
}
