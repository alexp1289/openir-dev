package com.openirstudio

import com.openirstudio.settings.SettingsJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SettingsJsonTest {
    @Test fun roundTrip() {
        val m = mapOf("palette" to "IRONBOW", "photoFolder" to "content://tree/primary%3AOpenIR", "weird" to "a\"b\\c\nd", "cal.p3.HIGH" to "1.02|-0.5", "empty" to "")
        assertEquals(m, SettingsJson.decode(SettingsJson.encode(m)))
    }

    @Test fun emptyRoundTrip() = assertEquals(emptyMap(), SettingsJson.decode(SettingsJson.encode(emptyMap())))

    @Test fun rejectsForeignJson() { assertFailsWith<IllegalArgumentException> { SettingsJson.decode("{\"a\":1}") } }
}
