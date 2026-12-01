package `in`.pratik.smartexpenses.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FormattersTest {
    @Test fun formatsRupeesWithIndianDigitGrouping() {
        assertEquals("₹1,00,000.50", formatInr(100000.5, 2))
        assertEquals("₹1,23,45,678", formatInr(12345678.0, 0))
        assertEquals("₹-1,23,456.00", formatInr(-123456.0, 2))
    }

}
