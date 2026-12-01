package `in`.pratik.smartexpenses.notification

// ─────────────────────────────────────────────────────────────────────────────
// CategoryNotification.kt
//
// Shows rich notifications for:
//   • New card transactions (with Confirm / Change actions when guessed)
//   • Possible duplicate charges ("was this transaction successful?" + Keep/Remove)
//   • Refund / reversal / decline SMS alerts
// ─────────────────────────────────────────────────────────────────────────────

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import `in`.pratik.smartexpenses.R
import `in`.pratik.smartexpenses.engine.*
import `in`.pratik.smartexpenses.ui.MainActivity
import `in`.pratik.smartexpenses.widget.WidgetUpdater
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CategoryNotification @Inject constructor(
    @ApplicationContext private val ctx: Context,
) {
    companion object {
        const val CHANNEL_ID   = "card_transactions"
        const val CHANNEL_NAME = "Card transactions"

        // Intent extras
        const val EXTRA_TX_ID       = "tx_id"
        const val EXTRA_CATEGORY    = "category"
        const val EXTRA_CHANNEL     = "channel"
        const val EXTRA_MERCHANT    = "merchant"

        // Actions
        const val ACTION_CONFIRM        = "in.pratik.smartexpenses.CONFIRM"
        const val ACTION_KEEP_DUPLICATE = "in.pratik.smartexpenses.KEEP_DUPLICATE"
        const val ACTION_REMOVE_TX      = "in.pratik.smartexpenses.REMOVE_TX"
        const val ACTION_OPEN           = "in.pratik.smartexpenses.OPEN_UNCONFIRMED"
    }

    init { createChannel() }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH
        ).apply { description = "Alerts for card spends, duplicate checks, and refunds." }
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    fun show(tx: Transaction) {
        val cardEnum = tx.card
        val cardShort = cardEnum?.let { cardById(it).short } ?: tx.cardKey.removePrefix("CUSTOM_").let { "Card $it" }
        val amount = "₹%.0f".format(tx.amount)
        val catLabel = tx.category.label
        val kindLabel = if (cardEnum != null) {
            when (classify(cardEnum, tx.category, tx.channel, tx.amount, tx.date, AppConfig())) {
                Kind.ACCEL -> "10% bucket"
                Kind.A25   -> "25% bucket"
                Kind.U10   -> "10% bucket"
                Kind.S3    -> "3% bucket"
                Kind.BASE  -> if (cardEnum == CardId.HSBC) "1.5% base" else "1% base"
                Kind.NONE  -> "0% excluded"
            }
        } else {
            "tracked spend"
        }

        val notifId = tx.id.hashCode()
        val openPending = openPendingIntent(notifId + 1, tx.id)

        val builder = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cashback)
            .setContentTitle("$cardShort  $amount")
            .setContentText("${tx.merchant} · $catLabel · $kindLabel")
            .setSubText(if (tx.guessed) "Category needed — tap to confirm" else "Auto-categorized · Tap to open")
            .setPriority(if (tx.guessed) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(if (tx.guessed) openPending else openHomeIntent(notifId + 2))

        if (tx.guessed) {
            val confirmIntent = Intent(ctx, NotificationActionReceiver::class.java).apply {
                action = ACTION_CONFIRM
                putExtra(EXTRA_TX_ID,    tx.id)
                putExtra(EXTRA_CATEGORY, tx.category.name)
                putExtra(EXTRA_CHANNEL,  tx.channel.name)
                putExtra(EXTRA_MERCHANT, tx.merchant)
            }
            val confirmPi = PendingIntent.getBroadcast(
                ctx, notifId, confirmIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "✓ Confirm as $catLabel", confirmPi)
            builder.addAction(0, "Change category", openPending)
        }

        notifySafely(notifId, builder)
    }

    fun showDuplicateAlert(tx: Transaction, reason: String) {
        val cardShort = tx.card?.let { cardById(it).short } ?: tx.cardKey.removePrefix("CUSTOM_").let { "Card $it" }
        val amount = "₹%.0f".format(tx.amount)
        val notifId = tx.id.hashCode()

        val keepIntent = Intent(ctx, NotificationActionReceiver::class.java).apply {
            action = ACTION_KEEP_DUPLICATE
            putExtra(EXTRA_TX_ID, tx.id)
        }
        val keepPi = PendingIntent.getBroadcast(
            ctx, notifId + 10, keepIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val removeIntent = Intent(ctx, NotificationActionReceiver::class.java).apply {
            action = ACTION_REMOVE_TX
            putExtra(EXTRA_TX_ID, tx.id)
        }
        val removePi = PendingIntent.getBroadcast(
            ctx, notifId + 11, removeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cashback)
            .setContentTitle("⚠ Possible duplicate · $cardShort $amount")
            .setContentText("${tx.merchant}: $reason. Was this successful?")
            .setStyle(NotificationCompat.BigTextStyle().bigText("${tx.merchant} ($amount) — $reason. Confirm whether both charges succeeded."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPendingIntent(notifId + 12, tx.id))
            .addAction(0, "✓ Keep both", keepPi)
            .addAction(0, "✕ Failed (remove)", removePi)

        notifySafely(notifId, builder)
    }

    fun showTransactionAlert(alert: TransactionAlert) {
        val cardShort = alert.card?.let { cardById(it).short } ?: alert.cardKey.removePrefix("CUSTOM_").let { "Card $it" }
        val amount = "₹%.0f".format(alert.amount)
        val notifId = alert.id.hashCode()
        val title = if (alert.type == AlertType.REFUND) {
            "↩ Refund / Reversal · $cardShort $amount"
        } else {
            "⚠ Failed / Declined · $cardShort $amount"
        }

        val builder = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cashback)
            .setContentTitle(title)
            .setContentText("Tap Pending to confirm if the original charge succeeded.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPendingIntent(notifId + 20, alert.id))

        notifySafely(notifId, builder)
    }

    private fun openPendingIntent(reqCode: Int, itemId: String): PendingIntent {
        val openIntent = Intent(ctx, MainActivity::class.java).apply {
            action = ACTION_OPEN
            putExtra(EXTRA_TX_ID, itemId)
            putExtra(WidgetUpdater.EXTRA_DEST_TAB, "PENDING")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            ctx, reqCode, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openHomeIntent(reqCode: Int): PendingIntent {
        val openIntent = Intent(ctx, MainActivity::class.java).apply {
            putExtra(WidgetUpdater.EXTRA_DEST_TAB, "HOME")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            ctx, reqCode, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun notifySafely(id: Int, builder: NotificationCompat.Builder) {
        runCatching {
            NotificationManagerCompat.from(ctx).notify(id, builder.build())
        }
    }
}
