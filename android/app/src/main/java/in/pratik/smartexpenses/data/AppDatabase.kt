package `in`.pratik.smartexpenses.data

// ─────────────────────────────────────────────────────────────────────────────
// AppDatabase.kt — Room database definition
// ─────────────────────────────────────────────────────────────────────────────

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [TransactionEntity::class, AlertEntity::class, CardBillEntity::class, EmailImportEntity::class, UnassignedAlertEntity::class, DismissedGapEntity::class],
    version  = 7,
    exportSchema = false,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
}
