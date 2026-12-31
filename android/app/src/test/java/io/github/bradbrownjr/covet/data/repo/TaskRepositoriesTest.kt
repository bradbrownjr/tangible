package io.github.bradbrownjr.tangible.data.repo

import io.github.bradbrownjr.tangible.data.remote.ChoreDto
import io.github.bradbrownjr.tangible.data.remote.DueAlertDto
import io.github.bradbrownjr.tangible.data.sync.PendingPayload
import io.github.bradbrownjr.tangible.data.sync.WaitingChange
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

class TaskRepositoriesTest {
    private val zone = TimeZone.getDefault()

    @Before fun maine() = TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
    @After fun restore() = TimeZone.setDefault(zone)

    private fun chore(id: String, due: String?, interval: Int? = 7, last: String? = null) = ChoreDto(
        id = id, name = id, interval_days = interval, next_due_at = due, last_completed_at = last,
        created_at = "x", updated_at = "x",
    )

    private fun done(choreId: String, at: String) = WaitingChange("COMPLETE_CHORE", PendingPayload(chore_id = choreId), Instant.parse(at))

    @Test fun `a waiting completion moves the chore to its next date`() {
        val chores = listOf(chore("dust", "2026-12-30T00:00:00Z"), chore("mop", "2027-01-02T00:00:00Z"))
        val shown = chores.withCompletions(listOf(done("dust", "2026-12-31T15:00:00Z")))
        assertEquals(listOf("mop", "dust"), shown.map { it.id })
        assertEquals("2026-12-31T15:00:00Z", shown[1].last_completed_at)
        assertEquals("2027-01-07T15:00:00Z", shown[1].next_due_at)
    }

    @Test fun `a one-time chore is gone once it is done`() {
        val chores = listOf(chore("once", null, interval = null), chore("other", null, interval = null))
        assertEquals(listOf("other"), chores.withCompletions(listOf(done("once", "2026-12-31T15:00:00Z"))).map { it.id })
    }

    @Test fun `a daily chore can be done again on the next day without a connection`() {
        val due = listOf(chore("dishes", "2026-12-28T00:00:00Z", interval = 1))
        val once = due.withCompletions(listOf(done("dishes", "2026-12-29T15:00:00Z"))).single()
        assertFalse(once.canComplete(Instant.parse("2026-12-30T14:00:00Z")))
        assertTrue(once.canComplete(Instant.parse("2026-12-30T16:00:00Z")))
        val twice = due.withCompletions(
            listOf(done("dishes", "2026-12-29T15:00:00Z"), done("dishes", "2026-12-30T16:00:00Z")),
        ).single()
        assertEquals("2026-12-31T16:00:00Z", twice.next_due_at)
    }

    @Test fun `a newer completion by somebody else is not undone`() {
        val theirs = chore("dust", "2027-01-08T00:00:00Z", last = "2027-01-01T12:00:00Z")
        assertEquals(theirs, listOf(theirs).withCompletions(listOf(done("dust", "2026-12-31T15:00:00Z"))).single())
    }

    @Test fun `a chore can be completed only when the server accepts it`() {
        val now = Instant.parse("2026-12-31T12:00:00Z")
        assertTrue(chore("a", null).canComplete(now))
        assertTrue(chore("a", "2026-12-31T00:00:00Z").canComplete(now))
        assertFalse(chore("a", "2027-01-01T00:00:00Z").canComplete(now))
        assertFalse(chore("a", "2027-01-01T00:00:00Z", interval = null).canComplete(now))
        assertFalse(chore("a", null, interval = null, last = "2026-12-01T00:00:00Z").canComplete(now))
    }

    @Test fun `east of Greenwich a day starts before the server says so`() {
        val due = chore("a", "2026-12-31T00:00:00Z")
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
        assertFalse(due.canComplete(Instant.parse("2026-12-30T23:30:00Z")))
        assertTrue(due.canComplete(Instant.parse("2026-12-31T00:00:00Z")))
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        assertFalse(due.canComplete(Instant.parse("2026-12-31T04:59:00Z")))
        assertTrue(due.canComplete(Instant.parse("2026-12-31T05:00:00Z")))
    }

    private fun alert(id: String, due: String?, severity: String = "warning") =
        DueAlertDto(id = id, kind = "chore_due", severity = severity, title = id, due_at = due)

    @Test fun `an alert follows the waiting completions`() {
        fun completed(chore: String, at: String, interval: Int?) =
            WaitingChange("COMPLETE_CHORE", PendingPayload(chore_id = chore, interval_days = interval), Instant.parse(at))
        val alerts = listOf(
            alert("chore-dishes", "2026-12-28T00:00:00Z"),
            alert("chore-once", "2026-12-28T00:00:00Z"),
            alert("chore-later", "2027-01-08T00:00:00Z"),
            alert("task-tap", "2026-12-28T00:00:00Z"),
            alert("low-stock-1", null),
        )
        val shown = alerts.after(
            listOf(
                completed("dishes", "2026-12-29T15:00:00Z", 1),
                completed("dishes", "2026-12-30T16:00:00Z", 1),
                completed("once", "2026-12-30T16:00:00Z", null),
                completed("later", "2026-12-30T16:00:00Z", 7),
                WaitingChange("COMPLETE_TASK", PendingPayload(task_id = "tap"), Instant.parse("2026-12-30T16:00:00Z")),
            ),
        )
        assertEquals(
            listOf("chore-dishes" to "2026-12-31T16:00:00Z", "chore-later" to "2027-01-08T00:00:00Z", "low-stock-1" to null),
            shown.map { it.id to it.due_at },
        )
    }

    @Test fun `alerts are chosen by the days left now`() {
        val alerts = listOf(
            alert("late", "2020-01-01T00:00:00Z"),
            alert("week", "2027-01-05T00:00:00Z"),
            alert("month", "2027-01-25T00:00:00Z"),
            alert("stock", null),
        )
        assertEquals(listOf("late", "week", "stock"), alerts.within(7, Instant.parse("2026-12-31T12:00:00Z")).map { it.id })
        assertEquals(4, alerts.within(7, Instant.parse("2027-01-20T12:00:00Z")).size)
        // Saved as "warning", and past its date since.
        assertTrue(alerts[0].isOverdue())
        assertFalse(alerts[3].isOverdue())
    }
}
