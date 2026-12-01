package `in`.pratik.smartexpenses.ui

internal fun ordinalDay(day: Int): String = when (day % 100) {
    11, 12, 13 -> "${day}th"
    else -> "$day${when (day % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }}"
}
