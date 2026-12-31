package io.github.bradbrownjr.tangible.data.repo

import com.squareup.moshi.Moshi
import io.github.bradbrownjr.tangible.data.local.SavedReplies
import io.github.bradbrownjr.tangible.data.parseServerDate
import io.github.bradbrownjr.tangible.data.remote.ChoreCompletePayloadDto
import io.github.bradbrownjr.tangible.data.remote.ChoreCreateDto
import io.github.bradbrownjr.tangible.data.remote.ChoreDto
import io.github.bradbrownjr.tangible.data.remote.CreateTaskBody
import io.github.bradbrownjr.tangible.data.remote.DueAlertDto
import io.github.bradbrownjr.tangible.data.remote.ScoreboardEntryDto
import io.github.bradbrownjr.tangible.data.remote.StandaloneTaskDto
import io.github.bradbrownjr.tangible.data.remote.TangibleApi
import io.github.bradbrownjr.tangible.data.remote.TaskCompleteDto
import io.github.bradbrownjr.tangible.data.sync.MutationQueue
import io.github.bradbrownjr.tangible.data.sync.PendingPayload
import io.github.bradbrownjr.tangible.data.sync.WaitingChange
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

/*
 * These work like the ones in Repositories.kt, with one difference: `observe...()`
 * gives null while nothing was ever copied from the server, to tell that from a
 * list that is empty.
 */

private const val TASKS = "tasks"
private const val ALERTS = "alerts"
private const val SCOREBOARD = "scoreboard"

private fun choresKey(collectionId: String?) = if (collectionId == null) "chores" else "chores:$collectionId"

/** The most days ahead that the Alerts screen can show. */
const val MAX_ALERT_DAYS = 90

@Singleton
class ChoreRepository @Inject constructor(
    private val api: TangibleApi,
    private val saved: SavedReplies,
    private val mutations: MutationQueue,
    private val moshi: Moshi,
    private val copy: SavedCopy,
    private val alerts: AlertRepository,
) {
    /**
     * The chores of a collection or, for null, the user's own ones outside any
     * collection. Completions that wait to be sent already count.
     */
    fun observe(collectionId: String?): Flow<List<ChoreDto>?> =
        combine(saved.observeOrNull(choresKey(collectionId), ChoreDto::class.java), mutations.waiting) { chores, waiting ->
            chores?.withCompletions(waiting)
        }.distinctUntilChanged()

    suspend fun refresh(collectionId: String?) = copy.refresh(
        read = { if (collectionId == null) api.listStandaloneChores() else api.listChores(collectionId) },
        save = { saved.save(choresKey(collectionId), ChoreDto::class.java, it) },
    )

    /** Returns false if the server can't be reached: the chore is then added later. */
    suspend fun create(collectionId: String?, chore: ChoreCreateDto): Boolean {
        val payload = PendingPayload(
            collection_id = collectionId,
            name = chore.name,
            notes = chore.notes,
            interval_days = chore.interval_days,
            next_due_at = chore.next_due_at,
        )
        val sent = mutations.sendOrQueue("CREATE_CHORE", payload) { key ->
            copy.change({
                if (collectionId == null) api.createStandaloneChore(chore, key)
                else api.createChore(collectionId, chore, key)
            }) { saved.choreCreated(it) }
        } != null
        if (sent) refreshAfterChange { alerts.refresh() }
        return sent
    }

    /** Sends only [fields], where null empties a field. */
    suspend fun updateFields(id: String, fields: Map<String, Any?>) {
        copy.change({ api.patchChore(id, moshi.fieldsBody(fields)) }) { saved.choreChanged(it) }
        refreshAfterChange { alerts.refresh() }
    }

    /** If the server can't be reached, it is told later, with the time it was done. */
    suspend fun complete(chore: ChoreDto, notes: String? = null) {
        val payload = PendingPayload(
            chore_id = chore.id, name = chore.name, notes = notes, interval_days = chore.interval_days,
        )
        mutations.sendOrQueue("COMPLETE_CHORE", payload) { key ->
            copy.change({ api.completeChore(chore.id, ChoreCompletePayloadDto(notes = notes), key) }) {
                saved.choreChanged(it)
            }
        }
    }

    suspend fun delete(chore: ChoreDto) = copy.change({ api.deleteChore(chore.id) }) {
        saved.update(choresKey(chore.collection_id), ChoreDto::class.java) { chores ->
            chores.filter { it.id != chore.id }
        }
        saved.moveAlert(choreAlert(chore.id), null)
    }
}

@Singleton
class TaskRepository @Inject constructor(
    private val api: TangibleApi,
    private val saved: SavedReplies,
    private val mutations: MutationQueue,
    private val moshi: Moshi,
    private val copy: SavedCopy,
    private val alerts: AlertRepository,
) {
    /** Open tasks, without the ones whose completion is waiting to be sent. */
    fun observe(): Flow<List<StandaloneTaskDto>?> =
        combine(saved.observeOrNull(TASKS, StandaloneTaskDto::class.java), mutations.waiting) { tasks, waiting ->
            val done = waiting.mapNotNull { it.payload.task_id }.toSet()
            tasks?.filter { it.id !in done }
        }.distinctUntilChanged()

    suspend fun refresh() =
        copy.refresh(api::getTasks) { saved.save(TASKS, StandaloneTaskDto::class.java, it) }

    /** A new task has no date yet, and so no alert. */
    suspend fun create(collectionId: String, title: String, notes: String?): StandaloneTaskDto =
        copy.change({ api.createTask(collectionId, CreateTaskBody(title, notes)) }) { new ->
            saved.update(TASKS, StandaloneTaskDto::class.java) { tasks -> tasks.filter { it.id != new.id } + new }
        }

    /** Sends only [fields], where null empties a field. */
    suspend fun updateFields(id: String, fields: Map<String, Any?>) {
        copy.change({ api.patchTask(id, moshi.fieldsBody(fields)) }) { new ->
            // Somebody else may have completed it meanwhile.
            if (new.completed_at != null) return@change saved.taskClosed(id)
            saved.update(TASKS, StandaloneTaskDto::class.java) { tasks -> tasks.map { if (it.id == id) new else it } }
            saved.moveAlert(taskAlert(id), new.due_at)
        }
        refreshAfterChange { alerts.refresh() }
    }

    /**
     * If the server can't be reached, it is told later, with the time it was done.
     * Needs no Idempotency-Key: a task can be completed only once, so the server
     * answers a repeat with 409.
     */
    suspend fun complete(task: StandaloneTaskDto) {
        mutations.sendOrQueue("COMPLETE_TASK", PendingPayload(task_id = task.id, name = task.title)) {
            copy.change({ api.completeTask(task.id, TaskCompleteDto()) }) { saved.taskClosed(task.id) }
        }
    }

    suspend fun delete(id: String) = copy.change({ api.deleteTask(id) }) { saved.taskClosed(id) }

    fun observeScoreboard(): Flow<List<ScoreboardEntryDto>?> =
        saved.observeOrNull(SCOREBOARD, ScoreboardEntryDto::class.java)

    suspend fun refreshScoreboard() =
        copy.refresh(api::getScoreboard) { saved.save(SCOREBOARD, ScoreboardEntryDto::class.java, it) }
}

@Singleton
class AlertRepository @Inject constructor(
    private val api: TangibleApi,
    private val saved: SavedReplies,
    private val mutations: MutationQueue,
    private val copy: SavedCopy,
) {
    /** Alerts for the next [MAX_ALERT_DAYS] days, see [within]. Completions that wait already count. */
    fun observe(): Flow<List<DueAlertDto>?> =
        combine(saved.observeOrNull(ALERTS, DueAlertDto::class.java), mutations.waiting) { alerts, waiting ->
            alerts?.after(waiting)
        }.distinctUntilChanged()

    suspend fun refresh() = copy.refresh({ api.getAlerts(withinDays = MAX_ALERT_DAYS) }) {
        saved.save(ALERTS, DueAlertDto::class.java, it)
    }
}

/** The alerts for the next [days] days, counted from now and not from when they were saved. */
fun List<DueAlertDto>.within(days: Int, now: Instant = Instant.now()): List<DueAlertDto> {
    val end = now.plus(Duration.ofDays(days.toLong()))
    return filter { alert -> alert.due_at?.let(::parseServerDate)?.let { it <= end } ?: true }
}

/** An alert can have become overdue since it was saved. */
fun DueAlertDto.isOverdue(now: Instant = Instant.now()): Boolean =
    due_at?.let(::parseServerDate)?.let { it <= now } ?: (severity == "critical")

/** The ids the server gives the alerts for a chore and for a task. */
private fun choreAlert(choreId: String) = "chore-$choreId"
private fun taskAlert(taskId: String) = "task-$taskId"

/** Changes the date of a saved alert, or deletes it if there is no date any more. */
private suspend fun SavedReplies.moveAlert(id: String, due: String?) =
    update(ALERTS, DueAlertDto::class.java) { alerts ->
        alerts.mapNotNull { if (it.id != id) it else due?.let { day -> it.copy(due_at = day) } }
    }

/** The alerts as they will be once the server has got the completions that are waiting. */
internal fun List<DueAlertDto>.after(waiting: List<WaitingChange>): List<DueAlertDto> {
    val closed = waiting.mapNotNullTo(mutableSetOf()) { it.payload.task_id?.let(::taskAlert) }
    val chores = waiting.filter { it.payload.chore_id != null }.groupBy { choreAlert(it.payload.chore_id!!) }
    return filter { it.id !in closed }.mapNotNull { alert ->
        chores[alert.id].orEmpty().fold<WaitingChange, DueAlertDto?>(alert) { current, change ->
            val due = current?.due_at?.let(::parseServerDate)
            when {
                // The server already has it, or the chore was not due.
                due == null || due > change.madeAt -> current
                else -> change.payload.interval_days?.let { days ->
                    current.copy(due_at = change.madeAt.plus(Duration.ofDays(days.toLong())).toString())
                }
            }
        }
    }
}

/** Puts a new chore in the saved copy. Call it inside [SavedCopy.change]. */
internal suspend fun SavedReplies.choreCreated(chore: ChoreDto) =
    update(choresKey(chore.collection_id), ChoreDto::class.java) { chores ->
        chores.filter { it.id != chore.id } + chore
    }

/** Puts a chore that was completed or edited in the saved copy. Call it inside [SavedCopy.change]. */
internal suspend fun SavedReplies.choreChanged(chore: ChoreDto) {
    update(choresKey(chore.collection_id), ChoreDto::class.java) { chores ->
        chores.mapNotNull { if (it.id == chore.id) chore.takeUnless(ChoreDto::isFinished) else it }
    }
    moveAlert(choreAlert(chore.id), chore.next_due_at.takeUnless { chore.isFinished() })
}

/** Takes a completed or deleted task off the saved copy. Call it inside [SavedCopy.change]. */
internal suspend fun SavedReplies.taskClosed(taskId: String) {
    update(TASKS, StandaloneTaskDto::class.java) { tasks -> tasks.filter { it.id != taskId } }
    moveAlert(taskAlert(taskId), null)
}

/** A one-time chore that was done. The server leaves those out of its lists. */
private fun ChoreDto.isFinished() = interval_days == null && last_completed_at != null

/**
 * Whether the server would accept a completion now. It compares a date without a
 * time in UTC, which east of Greenwich is later than the start of that day.
 */
fun ChoreDto.canComplete(now: Instant = Instant.now()): Boolean {
    if (isFinished()) return false
    val due = next_due_at ?: return true
    val moments = listOfNotNull(parseServerDate(due), parseServerDate(due, ZoneOffset.UTC))
    return moments.all { it <= now }
}

/** The chores as they will be once the server has got the completions that are waiting. */
internal fun List<ChoreDto>.withCompletions(waiting: List<WaitingChange>): List<ChoreDto> {
    val completions = waiting.filter { it.payload.chore_id != null }.groupBy { it.payload.chore_id }
    return mapNotNull { chore ->
        completions[chore.id].orEmpty()
            .fold(chore) { current, change -> current.completedAt(change.madeAt) }
            .takeUnless(ChoreDto::isFinished)
    }.sortedWith(compareBy(nullsLast()) { chore -> chore.next_due_at?.let(::parseServerDate) })
}

private fun ChoreDto.completedAt(done: Instant): ChoreDto {
    val last = last_completed_at?.let(::parseServerDate)
    // The server already has it, or somebody else did the chore since.
    if (last != null && last >= done) return this
    return copy(
        last_completed_at = done.toString(),
        next_due_at = interval_days?.let { done.plus(Duration.ofDays(it.toLong())).toString() },
    )
}
