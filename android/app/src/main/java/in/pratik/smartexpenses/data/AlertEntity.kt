package `in`.pratik.smartexpenses.data

// ─────────────────────────────────────────────────────────────────────────────
// AlertEntity.kt — Room entity for refund / reversal / declined SMS alerts
// ─────────────────────────────────────────────────────────────────────────────

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

import `in`.pratik.smartexpenses.engine.AlertType
import `in`.pratik.smartexpenses.engine.CardId
import `in`.pratik.smartexpenses.engine.TransactionAlert
import `in`.pratik.smartexpenses.engine.toLocalDate

@Entity(
    tableName = "transaction_alerts",
    indices = [
        Index(value = ["card", "type", "date", "amount", "details"], unique = true)
    ]
)
data class AlertEntity(
    @PrimaryKey val id: String,
    val card: String,               // CardId.name
    val type: String,               // AlertType.name ("REFUND" | "DECLINED")
    val amount: Double,
    val date: String,               // ISO yyyy-MM-dd
    val time: String,
    val merchant: String,
    val matchedTxId: String?,       // matching spend tx id if found
    val details: String,
    val status: String = "PENDING", // "PENDING" | "DISMISSED"
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toDomain() = TransactionAlert(
        id          = id,
        cardKey     = card,
        type        = AlertType.valueOf(type),
        amount      = amount,
        date        = date.toLocalDate(),
        time        = time,
        merchant    = merchant,
        matchedTxId = matchedTxId,
        details     = details,
        status      = status,
    )
}
