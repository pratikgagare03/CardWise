package `in`.pratik.smartexpenses.receiver

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import `in`.pratik.smartexpenses.backup.DriveBackupManager
import java.util.concurrent.TimeUnit

@HiltWorker
class DriveBackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val backupManager: DriveBackupManager,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        if (inputData.getBoolean(KEY_RESTORE, false)) backupManager.restoreLatest()
        else backupManager.backupNow()
        Result.success()
    } catch (e: Exception) {
        if (e.message.orEmpty().contains("Reconnect Drive backup", ignoreCase = true)) Result.failure()
        else Result.retry()
    }

    companion object {
        private const val NAME = "smart_expenses_drive_backup"
        private const val KEY_RESTORE = "restore_latest"

        fun scheduleDaily(context: Context) {
            val request = PeriodicWorkRequestBuilder<DriveBackupWorker>(1, TimeUnit.DAYS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun pause(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(NAME)

        fun backupNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<DriveBackupWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork("${NAME}_now", ExistingWorkPolicy.REPLACE, request)
        }

        fun restoreLatest(context: Context) {
            val request = OneTimeWorkRequestBuilder<DriveBackupWorker>().setInputData(workDataOf(KEY_RESTORE to true)).build()
            WorkManager.getInstance(context).enqueueUniqueWork("${NAME}_restore", ExistingWorkPolicy.REPLACE, request)
        }
    }
}
