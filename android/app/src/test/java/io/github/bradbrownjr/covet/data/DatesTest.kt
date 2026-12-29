package io.github.bradbrownjr.tangible.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DatesTest {
    private val maine = ZoneId.of("America/New_York")
    private val zones = listOf(maine, ZoneId.of("UTC"), ZoneId.of("Asia/Tokyo"))

    @Test fun `plain date stays on its day in every zone`() {
        for (zone in zones) {
            assertEquals("2026-12-30", localDateLabel("2026-12-30T00:00:00Z", zone))
            assertEquals(0L, daysUntil("2026-12-30T00:00:00Z", zone, LocalDate.of(2026, 12, 30)))
        }
    }

    @Test fun `a time is shown on the local day`() {
        assertEquals("2026-12-29", localDateLabel("2026-12-30T00:30:00Z", maine))
        assertEquals("2026-12-30", localDateLabel("2026-12-29T19:30:00Z", ZoneId.of("Asia/Tokyo")))
    }

    @Test fun `older servers without a time zone are read as UTC`() {
        val expected = Instant.parse("2026-12-30T00:30:00Z")
        assertEquals(expected, parseServerDate("2026-12-30T00:30:00", maine))
        assertEquals(expected, parseServerDate("2026-12-30T00:30:00.000000+00:00", maine))
        assertEquals("2026-12-30", localDateLabel("2026-12-30T00:00:00", maine))
    }

    @Test fun `unreadable text does not crash`() {
        assertNull(parseServerDate("soon", maine))
        assertEquals("soon", localDateLabel("soon", maine))
    }
}
