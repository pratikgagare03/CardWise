package `in`.pratik.smartexpenses.receiver

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class EmailSyncStatus(
    val lastSuccessAt: Long = 0L,
    val added: Int = 0,
    val skipped: Int = 0,
    val held: Int = 0,
    val lastError: String = "",
    val running: Boolean = false,
)

class EmailSyncStatusStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("email_sync_status", Context.MODE_PRIVATE)
    private val flow = MutableStateFlow(read())
    val state: StateFlow<EmailSyncStatus> = flow

    fun started() { update(flow.value.copy(running = true, lastError = "")) }
    fun succeeded(added: Int, skipped: Int, held: Int) = update(EmailSyncStatus(System.currentTimeMillis(), added, skipped, held))
    fun failed(error: String, running: Boolean = false) = update(flow.value.copy(lastError = error.take(240), running = running))

    private fun read() = EmailSyncStatus(
        lastSuccessAt = prefs.getLong("last_success", 0L), added = prefs.getInt("added", 0),
        skipped = prefs.getInt("skipped", 0), held = prefs.getInt("held", 0),
        lastError = prefs.getString("error", "").orEmpty(),
    )

    private fun update(value: EmailSyncStatus) {
        prefs.edit().putLong("last_success", value.lastSuccessAt).putInt("added", value.added)
            .putInt("skipped", value.skipped).putInt("held", value.held).putString("error", value.lastError).apply()
        flow.value = value
    }

    companion object {
        @Volatile private var instance: EmailSyncStatusStore? = null
        fun get(context: Context): EmailSyncStatusStore = instance ?: synchronized(this) {
            instance ?: EmailSyncStatusStore(context.applicationContext).also { instance = it }
        }
    }
}
