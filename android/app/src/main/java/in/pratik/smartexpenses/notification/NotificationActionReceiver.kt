package `in`.pratik.smartexpenses.notification

// ─────────────────────────────────────────────────────────────────────────────
// NotificationActionReceiver.kt
//
// Handles quick-action buttons on notifications (Confirm, Keep duplicate, Remove failed)
// without opening the app. Updates Room, refreshes widgets, and dismisses the notification.
// ─────────────────────────────────────────────────────────────────────────────

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.AndroidEntryPoint
import `in`.pratik.smartexpenses.data.TransactionRepository
import `in`.pratik.smartexpenses.engine.Category
import `in`.pratik.smartexpenses.engine.Channel
import kotlinx.coroutines.*
import javax.inject.Inject

@AndroidEntryPoint
class NotificationActionReceiver : BroadcastReceiver() {

    @Inject lateinit var repository: TransactionRepository

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(CategoryNotification.EXTRA_TX_ID) ?: return
        val action = intent.action ?: return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                when (action) {
                    CategoryNotification.ACTION_CONFIRM -> {
                        val catName  = intent.getStringExtra(CategoryNotification.EXTRA_CATEGORY) ?: return@launch
                        val chanName = intent.getStringExtra(CategoryNotification.EXTRA_CHANNEL)  ?: return@launch
                        val merchant = intent.getStringExtra(CategoryNotification.EXTRA_MERCHANT) ?: return@launch
                        val category = runCatching { Category.valueOf(catName) }.getOrNull() ?: return@launch
                        val channel  = runCatching { Channel.valueOf(chanName) }.getOrNull()  ?: return@launch
                        repository.confirm(id, category, channel, merchant)
                    }
                    CategoryNotification.ACTION_KEEP_DUPLICATE -> {
                        repository.resolveDuplicateKeep(id)
                    }
                    CategoryNotification.ACTION_REMOVE_TX -> {
                        repository.delete(id)
                    }
                    else -> return@launch
                }
                NotificationManagerCompat.from(context).cancel(id.hashCode())
            } finally {
                pending.finish()
            }
        }
    }
}
