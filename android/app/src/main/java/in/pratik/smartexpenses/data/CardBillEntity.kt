package `in`.pratik.smartexpenses.data

// ─────────────────────────────────────────────────────────────────────────────
// CardBillEntity.kt — Room entity for latest statement bill & payment status
// ─────────────────────────────────────────────────────────────────────────────

import androidx.room.Entity
import androidx.room.PrimaryKey
import `in`.pratik.smartexpenses.engine.CardBill
import `in`.pratik.smartexpenses.engine.toLocalDate

@Entity(tableName = "card_bills")
data class CardBillEntity(
    @PrimaryKey val cardKey: String,
    val amountDue: Double,
    val dueDate: String,              // ISO yyyy-MM-dd
    val billDate: String,             // ISO yyyy-MM-dd
    val paidAmount: Double = 0.0,
    val appliedPayments: String = "", // comma-separated "yyyy-MM-dd|amt" keys for idempotency
) {
    fun toDomain() = CardBill(
        cardKey    = cardKey,
        amountDue  = amountDue,
        dueDate    = dueDate.toLocalDate(),
        billDate   = billDate.toLocalDate(),
        paidAmount = paidAmount,
    )
}
