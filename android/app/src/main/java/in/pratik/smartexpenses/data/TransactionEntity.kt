package `in`.pratik.smartexpenses.data

// ─────────────────────────────────────────────────────────────────────────────
// TransactionEntity.kt  — Room entity mapping to `transactions` table
// ─────────────────────────────────────────────────────────────────────────────

import androidx.room.*
import `in`.pratik.smartexpenses.engine.CardId
import `in`.pratik.smartexpenses.engine.Category
import `in`.pratik.smartexpenses.engine.Channel
import `in`.pratik.smartexpenses.engine.FuelPaymentMode

import `in`.pratik.smartexpenses.engine.Transaction
import `in`.pratik.smartexpenses.engine.toLocalDate

@Entity(
    tableName = "transactions",
    indices = [
        Index(value = ["card", "date", "time", "amount", "merchant"], unique = true)
    ]
)
data class TransactionEntity(
    @PrimaryKey val id: String,            // UUID generated on insert
    val card: String,                      // CardId.name()
    val amount: Double,
    val date: String,                      // ISO yyyy-MM-dd
    val time: String,                      // HH:mm:ss or "" for HSBC
    val merchant: String,
    val category: String,                  // Category.name()
    val channel: String,                   // Channel.name()
    val guessed: Boolean,                  // true = needs user confirmation
    val addedAt: Long = System.currentTimeMillis(),
    val reviewStatus: String = "",         // "" | "RESOLVED"
    val avl: Double? = null,
    val outstanding: Double? = null,
    val holder: String? = null,
    @ColumnInfo(defaultValue = "''") val sources: String = "",
    @ColumnInfo(defaultValue = "'ACTIVE'") val status: String = "ACTIVE",
    val heldMatchId: String? = null,
    val arrivedAt: String? = null,
    @ColumnInfo(defaultValue = "0") val recheckCategory: Boolean = false,
    @ColumnInfo(defaultValue = "'UNKNOWN'") val fuelPaymentMode: String = FuelPaymentMode.UNKNOWN.name,
) {
    fun toDomain() = Transaction(
        id           = id,
        cardKey      = card,
        amount       = amount,
        date         = date.toLocalDate(),
        time         = time,
        merchant     = merchant,
        category     = Category.valueOf(category),
        channel      = Channel.valueOf(channel),
        guessed      = guessed,
        reviewStatus = if (status == "HELD" && reviewStatus.isBlank()) "EMAIL_DUPLICATE" else reviewStatus,
        status = status,
        sources = sources,
        avl = avl,
        outstanding = outstanding,
        holder = holder,
        heldMatchId = heldMatchId,
        arrivedAt = arrivedAt,
        recheckCategory = recheckCategory,
        fuelPaymentMode = runCatching { FuelPaymentMode.valueOf(fuelPaymentMode) }
            .getOrDefault(FuelPaymentMode.UNKNOWN),
    )
}

// ── Type converters ───────────────────────────────────────────────────────────

class Converters {
    @TypeConverter fun cardToString(c: CardId): String = c.name
    @TypeConverter fun stringToCard(s: String): CardId = CardId.valueOf(s)

    @TypeConverter fun categoryToString(c: Category): String = c.name
    @TypeConverter fun stringToCategory(s: String): Category = Category.valueOf(s)

    @TypeConverter fun channelToString(c: Channel): String = c.name
    @TypeConverter fun stringToChannel(s: String): Channel = Channel.valueOf(s)
}
