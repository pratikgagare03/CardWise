package `in`.pratik.smartexpenses.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CompareOptionsTest {
    @Test fun comparePickerUsesTheSevenRequestedCategories() {
        assertEquals(
            listOf(PayType.DINING, PayType.GROCERY, PayType.SHOPPING_ONLINE, PayType.UPI, PayType.AIRTEL_BILL, PayType.UTILITY, PayType.OTHER),
            PayType.pickerOptions,
        )
    }

    @Test fun customCardRateIsUnverifiedByDefault() {
        assertFalse(CustomCardDef(id = "CUSTOM_TEST", name = "Test card", last4 = "1234").rateVerified)
    }
}
