package `in`.pratik.smartexpenses.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Gmail message IDs already consumed from the Apps Script feed. */
@Entity(tableName = "email_imports")
data class EmailImportEntity(
    @PrimaryKey val messageId: String,
    val importedAt: Long = System.currentTimeMillis(),
)
