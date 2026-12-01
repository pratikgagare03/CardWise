package `in`.pratik.smartexpenses.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "unassigned_alerts")
data class UnassignedAlertEntity(
    @PrimaryKey val messageId: String,
    val last4: String,
    val amount: Double,
    val date: String,
    val merchant: String,
    val avl: Double?,
    val arrivedAt: String?,
    val bank: String,
)
