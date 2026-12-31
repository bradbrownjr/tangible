package io.github.bradbrownjr.tangible.data

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/**
 * The server sends every date in UTC. A date without a time is stored as
 * midnight UTC, so it must not be converted: in Maine it would show as the day
 * before. Servers before 0.25.94 leave out the time zone; those are UTC too.
 */
private fun parseUtc(iso: String): LocalDateTime? = try {
    OffsetDateTime.parse(iso).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime()
} catch (_: DateTimeParseException) {
    try {
        LocalDateTime.parse(iso)
    } catch (_: DateTimeParseException) {
        null
    }
}

/** The moment a server date falls on. A plain date is local midnight of that day. */
fun parseServerDate(iso: String, zone: ZoneId = ZoneId.systemDefault()): Instant? {
    val utc = parseUtc(iso) ?: return null
    return if (utc.toLocalTime() == LocalTime.MIDNIGHT) {
        utc.toLocalDate().atStartOfDay(zone).toInstant()
    } else {
        utc.toInstant(ZoneOffset.UTC)
    }
}

/** The day to show for a server date, as `2026-12-30`. */
fun localDateLabel(iso: String, zone: ZoneId = ZoneId.systemDefault()): String =
    parseServerDate(iso, zone)?.atZone(zone)?.toLocalDate()?.toString() ?: iso.take(10)

/** Whole days from today to a server date. 0 is today, negative is past. */
fun daysUntil(
    iso: String,
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone),
): Long? = parseServerDate(iso, zone)?.let { ChronoUnit.DAYS.between(today, it.atZone(zone).toLocalDate()) }

/** Whether a server date has passed. */
fun isPast(iso: String): Boolean = parseServerDate(iso)?.let { it <= Instant.now() } ?: false

/** Whether [text] can be sent as a day: `2026-12-30`, or nothing. */
fun isDayOrEmpty(text: String): Boolean = text.isBlank() || try {
    LocalDate.parse(text.trim())
    true
} catch (_: DateTimeParseException) {
    false
}
