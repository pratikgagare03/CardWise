package `in`.pratik.smartexpenses.di

// ─────────────────────────────────────────────────────────────────────────────
// AppModule.kt — Hilt dependency injection bindings
// ─────────────────────────────────────────────────────────────────────────────

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import `in`.pratik.smartexpenses.data.AppDatabase
import `in`.pratik.smartexpenses.data.TransactionDao
import javax.inject.Singleton

private val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transactions ADD COLUMN reviewStatus TEXT NOT NULL DEFAULT ''")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS transaction_alerts (
                id TEXT NOT NULL PRIMARY KEY,
                card TEXT NOT NULL,
                type TEXT NOT NULL,
                amount REAL NOT NULL,
                date TEXT NOT NULL,
                time TEXT NOT NULL,
                merchant TEXT NOT NULL,
                matchedTxId TEXT,
                details TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'PENDING',
                createdAt INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE UNIQUE INDEX IF NOT EXISTS index_transaction_alerts_card_type_date_amount_details
            ON transaction_alerts(card, type, date, amount, details)
            """.trimIndent()
        )
    }
}

internal val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transactions ADD COLUMN avl REAL")
        db.execSQL("ALTER TABLE transactions ADD COLUMN outstanding REAL")
        db.execSQL("ALTER TABLE transactions ADD COLUMN holder TEXT")
        db.execSQL("ALTER TABLE transactions ADD COLUMN sources TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE transactions ADD COLUMN status TEXT NOT NULL DEFAULT 'ACTIVE'")
        db.execSQL("ALTER TABLE transactions ADD COLUMN heldMatchId TEXT")
        db.execSQL("ALTER TABLE transactions ADD COLUMN arrivedAt TEXT")
        db.execSQL("ALTER TABLE transactions ADD COLUMN recheckCategory INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE transactions SET status = 'HELD' WHERE reviewStatus IN ('EMAIL_DUPLICATE', 'SMS_DUPLICATE', 'MANUAL_DUPLICATE')")
        db.execSQL("CREATE TABLE IF NOT EXISTS unassigned_alerts (messageId TEXT NOT NULL PRIMARY KEY, last4 TEXT NOT NULL, amount REAL NOT NULL, date TEXT NOT NULL, merchant TEXT NOT NULL, avl REAL, arrivedAt TEXT, bank TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS dismissed_gaps (key TEXT NOT NULL PRIMARY KEY)")
    }
}

private val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transactions ADD COLUMN fuelPaymentMode TEXT NOT NULL DEFAULT 'UNKNOWN'")
    }
}

private val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS card_bills (
                cardKey TEXT NOT NULL PRIMARY KEY,
                amountDue REAL NOT NULL,
                dueDate TEXT NOT NULL,
                billDate TEXT NOT NULL,
                paidAmount REAL NOT NULL DEFAULT 0.0,
                appliedPayments TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
    }
}

private val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS email_imports (messageId TEXT NOT NULL PRIMARY KEY, importedAt INTEGER NOT NULL)")
    }
}

private val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("UPDATE transactions SET category = 'TANISHQ' WHERE UPPER(merchant) LIKE '%TANISHQ%'")
        db.execSQL("UPDATE transactions SET category = 'FOOD' WHERE category IN ('DINING', 'GROCERY', 'SHOPPING')")
    }
}

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides @Singleton
    fun provideDatabase(@ApplicationContext ctx: Context): AppDatabase =
        Room.databaseBuilder(ctx, AppDatabase::class.java, "smart_expenses.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
            .build()

    @Provides
    fun provideTransactionDao(db: AppDatabase): TransactionDao = db.transactionDao()
}
