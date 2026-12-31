package io.github.bradbrownjr.tangible.ui.screen.maintenance

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.bradbrownjr.tangible.R
import io.github.bradbrownjr.tangible.data.daysUntil
import io.github.bradbrownjr.tangible.data.isDayOrEmpty
import io.github.bradbrownjr.tangible.data.localDateLabel
import io.github.bradbrownjr.tangible.data.remote.ChoreCreateDto
import io.github.bradbrownjr.tangible.data.remote.ChoreDto
import io.github.bradbrownjr.tangible.data.remote.CollectionDto
import io.github.bradbrownjr.tangible.data.remote.ScoreboardEntryDto
import io.github.bradbrownjr.tangible.data.remote.StandaloneTaskDto
import io.github.bradbrownjr.tangible.data.remote.ServerStatus
import io.github.bradbrownjr.tangible.data.repo.ChoreRepository
import io.github.bradbrownjr.tangible.data.repo.CollectionRepository
import io.github.bradbrownjr.tangible.data.repo.TaskRepository
import io.github.bradbrownjr.tangible.data.repo.canComplete
import io.github.bradbrownjr.tangible.data.repo.putChanged
import io.github.bradbrownjr.tangible.ui.ChangeError
import io.github.bradbrownjr.tangible.ui.LoadErrorMessage
import io.github.bradbrownjr.tangible.ui.OfflineBanner
import io.github.bradbrownjr.tangible.ui.ShowOnce
import io.github.bradbrownjr.tangible.ui.UiError
import io.github.bradbrownjr.tangible.ui.addedLaterText
import io.github.bradbrownjr.tangible.ui.backOnline
import io.github.bradbrownjr.tangible.ui.failureOf
import io.github.bradbrownjr.tangible.ui.rememberErrorSnackbar
import io.github.bradbrownjr.tangible.ui.rememberNow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

enum class TaskTab { CHORES, MY_TASKS, SCOREBOARD }

/** One tab: what is saved on the phone, and how refreshing it went. */
data class SavedList<T>(
    /** Null if it was never saved on this phone. */
    val rows: List<T>? = null,
    val loading: Boolean = false,
    /** Why the last refresh failed. Only matters where nothing is saved. */
    val loadError: UiError? = null,
)

/** The form that is open. Not data classes: opening the same one again is a new one. */
sealed interface TaskDialog {
    class NewChore : TaskDialog
    class NewTask : TaskDialog
    class EditChore(val chore: ChoreDto) : TaskDialog
    class EditTask(val task: StandaloneTaskDto) : TaskDialog
}

data class MaintenanceUi(
    val chores: SavedList<ChoreDto> = SavedList(),
    val tasks: SavedList<StandaloneTaskDto> = SavedList(),
    val scoreboard: SavedList<ScoreboardEntryDto> = SavedList(),
    val collections: List<CollectionDto> = emptyList(),
    /** Chores and tasks that are being completed or deleted now. */
    val busy: Set<String> = emptySet(),
    val dialog: TaskDialog? = null,
    /** The form is sending. It stays open if that fails, and shows [error]. */
    val saving: Boolean = false,
    /** Why the last change failed. */
    val error: UiError? = null,
    /** Name of a new chore that waits for the server, until the user was told. */
    val addedLater: String? = null,
)

@HiltViewModel
class MaintenanceViewModel @Inject constructor(
    private val chores: ChoreRepository,
    private val tasks: TaskRepository,
    collections: CollectionRepository,
    serverStatus: ServerStatus,
) : ViewModel() {
    private val _state = MutableStateFlow(MaintenanceUi())
    val state: StateFlow<MaintenanceUi> = _state.asStateFlow()

    private val refreshJobs = mutableMapOf<TaskTab, Job>()

    init {
        viewModelScope.launch {
            chores.observe(null).collect { rows -> _state.update { it.copy(chores = it.chores.copy(rows = rows)) } }
        }
        viewModelScope.launch {
            tasks.observe().collect { rows -> _state.update { it.copy(tasks = it.tasks.copy(rows = rows)) } }
        }
        viewModelScope.launch {
            tasks.observeScoreboard().collect { rows ->
                _state.update { it.copy(scoreboard = it.scoreboard.copy(rows = rows)) }
            }
        }
        viewModelScope.launch {
            collections.observe().collect { rows -> _state.update { it.copy(collections = rows) } }
        }
        viewModelScope.launch { serverStatus.backOnline.collect { TaskTab.entries.forEach(::refresh) } }
    }

    fun refresh(tab: TaskTab) {
        fun show(loading: Boolean, error: UiError?) = _state.update {
            when (tab) {
                TaskTab.CHORES -> it.copy(chores = it.chores.copy(loading = loading, loadError = error))
                TaskTab.MY_TASKS -> it.copy(tasks = it.tasks.copy(loading = loading, loadError = error))
                TaskTab.SCOREBOARD -> it.copy(scoreboard = it.scoreboard.copy(loading = loading, loadError = error))
            }
        }
        refreshJobs[tab]?.cancel()
        show(loading = true, error = null)
        refreshJobs[tab] = viewModelScope.launch {
            val failure = failureOf {
                when (tab) {
                    TaskTab.CHORES -> chores.refresh(null)
                    TaskTab.MY_TASKS -> tasks.refresh()
                    TaskTab.SCOREBOARD -> tasks.refreshScoreboard()
                }
            }
            show(loading = false, error = failure)
        }
    }

    /** Completes or deletes the chore or task with this [id]. Tapping it again meanwhile does nothing. */
    private fun change(id: String, tab: TaskTab, send: suspend () -> Unit) {
        if (id in _state.value.busy) return
        _state.update { it.copy(busy = it.busy + id) }
        viewModelScope.launch {
            val failure = failureOf(send)
            _state.update { it.copy(busy = it.busy - id, error = failure ?: it.error) }
            // The server disagrees with what is on the screen.
            if (failure?.unreachable == false) refresh(tab)
        }
    }

    fun completeChore(chore: ChoreDto) = change(chore.id, TaskTab.CHORES) { chores.complete(chore) }

    fun deleteChore(chore: ChoreDto) = change(chore.id, TaskTab.CHORES) { chores.delete(chore) }

    fun completeTask(task: StandaloneTaskDto) = change(task.id, TaskTab.MY_TASKS) { tasks.complete(task) }

    fun deleteTask(task: StandaloneTaskDto) = change(task.id, TaskTab.MY_TASKS) { tasks.delete(task.id) }

    fun open(dialog: TaskDialog?) = _state.update { it.copy(dialog = dialog, saving = false, error = null) }

    /** Sends what was typed in the open form, then closes it unless the user already did. */
    private fun save(send: suspend () -> Unit) {
        val own = _state.value.dialog
        if (own == null || _state.value.saving) return
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val failure = failureOf(send)
            _state.update {
                when {
                    it.dialog !== own -> it
                    failure == null -> it.copy(dialog = null, saving = false)
                    else -> it.copy(saving = false, error = failure)
                }
            }
        }
    }

    fun createChore(collectionId: String?, name: String, notes: String?, intervalDays: Int?) = save {
        val sent = chores.create(collectionId, ChoreCreateDto(name, notes, intervalDays))
        if (!sent) _state.update { it.copy(addedLater = name) }
        else if (_state.value.chores.rows == null) refresh(TaskTab.CHORES)
    }

    fun updateChore(chore: ChoreDto, name: String, notes: String, intervalDays: Int?) {
        val changes = buildMap<String, Any?> {
            putChanged("name", name, chore.name)
            putChanged("notes", notes, chore.notes)
            if (intervalDays != chore.interval_days) put("interval_days", intervalDays)
        }
        if (changes.isEmpty()) open(null) else save { chores.updateFields(chore.id, changes) }
    }

    fun createTask(collectionId: String, title: String, notes: String?) =
        save {
            tasks.create(collectionId, title, notes)
            if (_state.value.tasks.rows == null) refresh(TaskTab.MY_TASKS)
        }

    fun updateTask(task: StandaloneTaskDto, title: String, notes: String, dueDay: String) {
        val changes = buildMap<String, Any?> {
            putChanged("title", title, task.title)
            putChanged("notes", notes, task.notes)
            // The field shows only the day, so an unchanged one keeps its time.
            putChanged("due_at", dueDay, task.due_at?.let { localDateLabel(it) })
        }
        if (changes.isEmpty()) open(null) else save { tasks.updateFields(task.id, changes) }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    fun clearAddedLater() = _state.update { it.copy(addedLater = null) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MaintenanceScreen(
    onBack: () -> Unit,
    showBackButton: Boolean = true,
    onNavigateToChores: (collectionId: String, collectionName: String) -> Unit = { _, _ -> },
    vm: MaintenanceViewModel = hiltViewModel(),
    onSwipeLeft: () -> Unit = {},
    onSwipeRight: () -> Unit = {},
) {
    val s by vm.state.collectAsState()
    val tabs = listOf(
        R.string.tasks_tab_chores    to TaskTab.CHORES,
        R.string.tasks_tab_my_tasks  to TaskTab.MY_TASKS,
        R.string.tasks_tab_scoreboard to TaskTab.SCOREBOARD,
    )
    val pagerState = rememberPagerState(pageCount = { tabs.size })
    val scope = rememberCoroutineScope()

    LaunchedEffect(pagerState.currentPage) { vm.refresh(tabs[pagerState.currentPage].second) }

    // A form shows its own error.
    val snackbarHostState = rememberErrorSnackbar(s.error.takeIf { s.dialog == null }, vm::clearError)
    snackbarHostState.ShowOnce(s.addedLater?.addedLaterText(), vm::clearAddedLater)

    val dragThresholdPx = with(LocalDensity.current) { 80.dp.toPx() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            var tasksDragAccum by remember { mutableFloatStateOf(0f) }
            Box(
                Modifier.pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = { tasksDragAccum = 0f },
                        onDragCancel = { tasksDragAccum = 0f },
                        onHorizontalDrag = { _, amount ->
                            tasksDragAccum += amount
                            if (tasksDragAccum < -dragThresholdPx) { tasksDragAccum = 0f; onSwipeLeft() }
                            else if (tasksDragAccum > dragThresholdPx) { tasksDragAccum = 0f; onSwipeRight() }
                        },
                    )
                }
            ) {
            TopAppBar(
                title = { Text(stringResource(R.string.tasks)) },
                navigationIcon = {
                    if (showBackButton) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                        }
                    }
                },
            )
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            OfflineBanner(R.string.offline_banner_tasks)
            ScrollableTabRow(selectedTabIndex = pagerState.currentPage) {
                tabs.forEachIndexed { index, (labelRes, _) ->
                    Tab(
                        selected = pagerState.currentPage == index,
                        onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                        text = { Text(stringResource(labelRes)) },
                    )
                }
            }
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                when (page) {
                    0 -> ChoresContent(s, vm)
                    1 -> MyTasksContent(s, vm)
                    2 -> ScoreboardContent(s.scoreboard, onRefresh = { vm.refresh(TaskTab.SCOREBOARD) })
                    else -> {}
                }
            }
        }
    }

    when (val dialog = s.dialog) {
        null -> Unit
        is TaskDialog.NewChore -> NewChoreDialog(s, vm, onDismiss = { vm.open(null) })
        is TaskDialog.NewTask -> NewTaskDialog(s, vm, onDismiss = { vm.open(null) })
        is TaskDialog.EditChore -> ChoreEditDialog(s, vm, dialog.chore, onDismiss = { vm.open(null) })
        is TaskDialog.EditTask -> TaskEditDialog(s, vm, dialog.task, onDismiss = { vm.open(null) })
    }
}

private fun choreRelativeDaysLabel(isoDate: String, now: Instant): String {
    val days = daysUntil(isoDate, today = now.atZone(ZoneId.systemDefault()).toLocalDate()) ?: return isoDate.take(10)
    return when {
        days < -1 -> "${-days} days overdue"
        days == -1L -> "1 day overdue"
        days == 0L -> "Due today"
        days == 1L -> "Due tomorrow"
        else -> "In $days days"
    }
}

@Composable
private fun ChoreCard(
    chore: ChoreDto,
    now: Instant,
    busy: Boolean,
    onComplete: () -> Unit,
    onDelete: () -> Unit,
    onEdit: () -> Unit,
) {
    val isCompletable = chore.canComplete(now)
    Card(modifier = Modifier.fillMaxWidth().alpha(if (isCompletable && !busy) 1f else 0.5f)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(chore.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                if (chore.interval_days != null) {
                    Text(
                        text = stringResource(R.string.chore_interval_label, chore.interval_days),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (chore.next_due_at != null) {
                    Text(
                        text = choreRelativeDaysLabel(chore.next_due_at, now),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (chore.notes != null) {
                    Text(
                        text = chore.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onComplete, enabled = isCompletable && !busy) {
                Icon(Icons.Default.Check, contentDescription = stringResource(R.string.chore_complete), tint = MaterialTheme.colorScheme.primary)
            }
            IconButton(onClick = onEdit, enabled = !busy) {
                Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.edit), tint = MaterialTheme.colorScheme.secondary)
            }
            IconButton(onClick = onDelete, enabled = !busy) {
                Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.cd_delete), tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun ChoreEditDialog(s: MaintenanceUi, vm: MaintenanceViewModel, chore: ChoreDto, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(chore.name) }
    var notes by remember { mutableStateOf(chore.notes ?: "") }
    var intervalDays by remember { mutableStateOf(chore.interval_days?.toString() ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.chore_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = intervalDays,
                    onValueChange = { intervalDays = it.filter { c -> c.isDigit() } },
                    label = { Text(stringResource(R.string.chore_interval_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text(stringResource(R.string.chore_notes_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                ChangeError(s.error)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { vm.updateChore(chore, name, notes, intervalDays.toIntOrNull()) },
                enabled = name.isNotBlank() && !s.saving,
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun ChoresContent(s: MaintenanceUi, vm: MaintenanceViewModel) {
    val chores = s.chores.rows
    val now = rememberNow()
    PullToRefreshBox(
        isRefreshing = s.chores.loading,
        onRefresh = { vm.refresh(TaskTab.CHORES) },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            if (chores == null && s.chores.loadError != null) {
                item { LoadErrorMessage(s.chores.loadError, onRetry = { vm.refresh(TaskTab.CHORES) }, Modifier.fillMaxWidth()) }
            }
            if (chores != null && chores.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.chores_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(chores.orEmpty(), key = { it.id }) { chore ->
                ChoreCard(
                    chore = chore,
                    now = now,
                    busy = chore.id in s.busy,
                    onComplete = { vm.completeChore(chore) },
                    onDelete = { vm.deleteChore(chore) },
                    onEdit = { vm.open(TaskDialog.EditChore(chore)) },
                )
            }
            item(key = "new_chore") {
                NewChoreCard(onClick = { vm.open(TaskDialog.NewChore()) })
            }
        }
    }
}

@Composable
private fun ScoreboardContent(scoreboard: SavedList<ScoreboardEntryDto>, onRefresh: () -> Unit) {
    val rows = scoreboard.rows
    PullToRefreshBox(
        isRefreshing = scoreboard.loading,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                rows == null -> item {
                    if (scoreboard.loadError != null) {
                        LoadErrorMessage(scoreboard.loadError, onRetry = onRefresh, Modifier.fillMaxWidth())
                    }
                }
                rows.isEmpty() -> item {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.tasks_scoreboard_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                else -> itemsIndexed(rows, key = { _, e -> e.user_id }) { index, entry ->
                    ScoreboardRow(index = index, entry = entry)
                }
            }
        }
    }
}

@Composable
private fun ScoreboardRow(index: Int, entry: ScoreboardEntryDto) {
    val medal = when (index) {
        0 -> "🥇"
        1 -> "🥈"
        2 -> "🥉"
        else -> "${index + 1}."
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = if (index < 3) 4.dp else 2.dp),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = medal, style = MaterialTheme.typography.titleLarge)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = entry.display_name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (entry.chore_count > 0) {
                        Text("✨ ${entry.chore_count}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (entry.maintenance_count > 0) {
                        Text("🔧 ${entry.maintenance_count}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (entry.task_count > 0) {
                        Text("✓ ${entry.task_count}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (entry.achievements.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        entry.achievements.forEach { badge ->
                            val emoji = when (badge) {
                                "first_finish"    -> "🏅"
                                "getting_started" -> "⭐"
                                "on_a_roll"       -> "🔥"
                                "power_user"      -> "💪"
                                "household_hero"  -> "🏆"
                                "legend"          -> "👑"
                                else              -> "🎖️"
                            }
                            Text(emoji, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            Text(
                text = entry.total.toString(),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}



@Composable
private fun MyTasksContent(s: MaintenanceUi, vm: MaintenanceViewModel) {
    val tasks = s.tasks.rows
    val now = rememberNow()
    PullToRefreshBox(
        isRefreshing = s.tasks.loading,
        onRefresh = { vm.refresh(TaskTab.MY_TASKS) },
        modifier = Modifier.fillMaxSize(),
    ) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        if (tasks == null && s.tasks.loadError != null) {
            item { LoadErrorMessage(s.tasks.loadError, onRetry = { vm.refresh(TaskTab.MY_TASKS) }, Modifier.fillMaxWidth()) }
        }
        items(tasks.orEmpty(), key = { it.id }) { task ->
            TaskCard(
                task = task,
                now = now,
                busy = task.id in s.busy,
                onComplete = { vm.completeTask(task) },
                onDelete = { vm.deleteTask(task) },
                onEdit = { vm.open(TaskDialog.EditTask(task)) },
            )
        }
        item(key = "new_task") {
            NewTaskCard(onClick = { vm.open(TaskDialog.NewTask()) })
        }
    }
    } // end PullToRefreshBox
}

@Composable
private fun TaskCard(
    task: StandaloneTaskDto,
    now: Instant,
    busy: Boolean,
    onComplete: () -> Unit,
    onDelete: () -> Unit,
    onEdit: () -> Unit,
) {
    val isOverdue = task.due_at != null && (daysUntil(task.due_at, today = now.atZone(ZoneId.systemDefault()).toLocalDate()) ?: 0) < 0
    Card(modifier = Modifier.fillMaxWidth().alpha(if (busy) 0.5f else 1f), elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = task.title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Row {
                    IconButton(onClick = onComplete, enabled = !busy) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = stringResource(R.string.tasks_complete),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    IconButton(onClick = onEdit, enabled = !busy) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = stringResource(R.string.edit),
                            tint = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    IconButton(onClick = onDelete, enabled = !busy) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = stringResource(R.string.tasks_delete_task),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            if (!task.notes.isNullOrBlank()) {
                Text(
                    text = task.notes!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (task.due_at != null) {
                Text(
                    text = if (isOverdue) stringResource(R.string.alert_overdue, localDateLabel(task.due_at))
                           else stringResource(R.string.alert_due, localDateLabel(task.due_at)),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isOverdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun TaskEditDialog(
    s: MaintenanceUi,
    vm: MaintenanceViewModel,
    task: StandaloneTaskDto,
    onDismiss: () -> Unit,
) {
    var title by remember { mutableStateOf(task.title) }
    var notes by remember { mutableStateOf(task.notes ?: "") }
    var dueDay by remember { mutableStateOf(task.due_at?.let { localDateLabel(it) } ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.tasks_new_task_title_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text(stringResource(R.string.tasks_new_task_notes_label)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = dueDay,
                    onValueChange = { dueDay = it },
                    label = { Text(stringResource(R.string.tasks_due_at_label)) },
                    isError = !isDayOrEmpty(dueDay),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ChangeError(s.error)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { vm.updateTask(task, title, notes, dueDay) },
                enabled = title.isNotBlank() && isDayOrEmpty(dueDay) && !s.saving,
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun NewChoreCard(onClick: () -> Unit) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    stringResource(R.string.new_chore),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun NewTaskCard(onClick: () -> Unit) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    stringResource(R.string.tasks_new_task),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewTaskDialog(
    s: MaintenanceUi,
    vm: MaintenanceViewModel,
    onDismiss: () -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var selectedCollectionId by remember { mutableStateOf(s.collections.firstOrNull()?.id ?: "") }
    var menuOpen by remember { mutableStateOf(false) }

    LaunchedEffect(s.collections) {
        if (selectedCollectionId.isBlank() && s.collections.isNotEmpty()) {
            selectedCollectionId = s.collections.first().id
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tasks_new_task)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.tasks_new_task_title_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                if (s.collections.isNotEmpty()) {
                    ExposedDropdownMenuBox(expanded = menuOpen, onExpandedChange = { menuOpen = it }) {
                        OutlinedTextField(
                            value = s.collections.firstOrNull { it.id == selectedCollectionId }?.name ?: "",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.tasks_new_task_collection_label)) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = menuOpen) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
                        )
                        ExposedDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            s.collections.forEach { col ->
                                DropdownMenuItem(
                                    text = { Text(col.name) },
                                    onClick = { selectedCollectionId = col.id; menuOpen = false },
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text(stringResource(R.string.tasks_new_task_notes_label)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                ChangeError(s.error)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { vm.createTask(selectedCollectionId, title.trim(), notes.trim().ifEmpty { null }) },
                enabled = title.isNotBlank() && selectedCollectionId.isNotBlank() && !s.saving,
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewChoreDialog(
    s: MaintenanceUi,
    vm: MaintenanceViewModel,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var intervalDays by remember { mutableStateOf("") }
    var selectedCollectionId by remember { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_chore)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.chore_name_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                ExposedDropdownMenuBox(expanded = menuOpen, onExpandedChange = { menuOpen = it }) {
                    val selectedName = s.collections.firstOrNull { it.id == selectedCollectionId }?.name
                        ?: stringResource(R.string.chore_no_collection)
                    OutlinedTextField(
                        value = selectedName,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.tasks_new_task_collection_label)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = menuOpen) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
                    )
                    ExposedDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chore_no_collection)) },
                            onClick = { selectedCollectionId = ""; menuOpen = false },
                        )
                        s.collections.forEach { col ->
                            DropdownMenuItem(
                                text = { Text(col.name) },
                                onClick = { selectedCollectionId = col.id; menuOpen = false },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = intervalDays,
                    onValueChange = { if (it.isEmpty() || it.all { c -> c.isDigit() }) intervalDays = it },
                    label = { Text(stringResource(R.string.chore_interval_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text(stringResource(R.string.chore_notes_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                ChangeError(s.error)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    vm.createChore(
                        collectionId = selectedCollectionId.ifEmpty { null },
                        name = name.trim(),
                        notes = notes.trim().ifEmpty { null },
                        intervalDays = intervalDays.toIntOrNull(),
                    )
                },
                enabled = name.isNotBlank() && !s.saving,
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
