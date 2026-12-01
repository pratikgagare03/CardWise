package `in`.pratik.smartexpenses.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "dismissed_gaps")
data class DismissedGapEntity(@PrimaryKey val key: String)
