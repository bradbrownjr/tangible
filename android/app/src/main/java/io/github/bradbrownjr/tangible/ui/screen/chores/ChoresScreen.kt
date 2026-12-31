package io.github.bradbrownjr.tangible.ui.screen.chores

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AssignmentTurnedIn
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.bradbrownjr.tangible.R
import io.github.bradbrownjr.tangible.data.isDayOrEmpty
import io.github.bradbrownjr.tangible.data.localDateLabel
import io.github.bradbrownjr.tangible.data.remote.ChoreCreateDto
import io.github.bradbrownjr.tangible.data.remote.ChoreDto
import io.github.bradbrownjr.tangible.data.remote.ServerStatus
import io.github.bradbrownjr.tangible.data.repo.ChoreRepository
import io.github.bradbrownjr.tangible.data.repo.canComplete
import io.github.bradbrownjr.tangible.ui.ChangeError
import io.github.bradbrownjr.tangible.ui.LoadErrorMessage
import io.github.bradbrownjr.tangible.ui.OfflineBanner
import io.github.bradbrownjr.tangible.ui.UiError
import io.github.bradbrownjr.tangible.ui.backOnline
import io.github.bradbrownjr.tangible.ui.failureOf
import io.github.bradbrownjr.tangible.ui.rememberAddedLaterSnackbar
import io.github.bradbrownjr.tangible.ui.rememberNow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject

// ---------------------------------------------------------------------------
// State
// ---------------------------------------------------------------------------

/** What is open over the list. Not data classes: opening the same one again is a new one. */
sealed interface ChoreDialog {
    class Add : ChoreDialog
    class Complete(val chore: ChoreDto) : ChoreDialog
    class Delete(val chore: ChoreDto) : ChoreDialog
}

data class ChoresUi(
    val collectionName: String = "",
    /** Null if they were never saved on this phone. */
    val chores: List<ChoreDto>? = null,
    val loading: Boolean = false,
    /** Why the last refresh failed. Only matters where nothing is saved. */
    val loadError: UiError? = null,
    val dialog: ChoreDialog? = null,
    /** The dialog is sending. It stays open if that fails, and shows [error]. */
    val saving: Boolean = false,
    val error: UiError? = null,
    /** Name of a new chore that waits for the server, until the user was told. */
    val addedLater: String? = null,
)

// ---------------------------------------------------------------------------
// ViewModel
// ---------------------------------------------------------------------------

@HiltViewModel
class ChoresViewModel @Inject constructor(
    private val repo: ChoreRepository,
    serverStatus: ServerStatus,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val collectionId: String = checkNotNull(savedStateHandle["collectionId"])

    private val _state = MutableStateFlow(ChoresUi(collectionName = savedStateHandle["collectionName"] ?: ""))
    val state: StateFlow<ChoresUi> = _state.asStateFlow()

    private var refreshJob: Job? = null

    init {
        refresh()
        viewModelScope.launch {
            repo.observe(collectionId).collect { chores ->
                _state.update { it.copy(chores = chores) }
                // Deleted because the collection is not shared any more. Let the server say so.
                if (chores == null && refreshJob?.isActive == false) refresh()
            }
        }
        viewModelScope.launch { serverStatus.backOnline.collect { refresh() } }
    }

    fun refresh() {
        refreshJob?.cancel()
        _state.update { it.copy(loading = true, loadError = null) }
        refreshJob = viewModelScope.launch {
            val failure = failureOf { repo.refresh(collectionId) }
            _state.update { it.copy(loading = false, loadError = failure) }
        }
    }

    fun open(dialog: ChoreDialog?) = _state.update { it.copy(dialog = dialog, saving = false, error = null) }

    /** Sends what was typed in the open dialog, then closes it unless the user already did. */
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
            // The server disagrees with what is on the screen.
            if (failure?.unreachable == false) refresh()
        }
    }

    fun createChore(name: String, notes: String?, intervalDays: Int?, nextDueAt: String?) = save {
        val sent = repo.create(collectionId, ChoreCreateDto(name, notes, intervalDays, nextDueAt))
        if (!sent) _state.update { it.copy(addedLater = name) }
        else if (_state.value.chores == null) refresh()
    }

    fun completeChore(chore: ChoreDto, notes: String?) = save { repo.complete(chore, notes) }

    fun deleteChore(chore: ChoreDto) = save { repo.delete(chore) }

    fun clearAddedLater() = _state.update { it.copy(addedLater = null) }
}

// ---------------------------------------------------------------------------
// Screen
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChoresScreen(
    onBack: () -> Unit,
    vm: ChoresViewModel = hiltViewModel(),
) {
    val s by vm.state.collectAsState()
    val now = rememberNow()
    val snackbarHostState = rememberAddedLaterSnackbar(s.addedLater, vm::clearAddedLater)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
            TopAppBar(
                title = {
                    Text(
                        if (s.collectionName.isNotBlank())
                            "${s.collectionName} — ${stringResource(R.string.chores)}"
                        else
                            stringResource(R.string.chores)
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
            )
            OfflineBanner(R.string.offline_banner_tasks)
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { vm.open(ChoreDialog.Add()) }) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_chore))
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val chores = s.chores
            when {
                chores == null && s.loadError != null ->
                    LoadErrorMessage(s.loadError!!, onRetry = vm::refresh, Modifier.align(Alignment.Center))
                chores == null -> {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                }
                chores.isEmpty() -> {
                    Text(
                        stringResource(R.string.chores_empty),
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
                    ) {
                        items(chores, key = { it.id }) { chore ->
                            ChoreCard(
                                chore = chore,
                                now = now,
                                onComplete = { vm.open(ChoreDialog.Complete(chore)) },
                                onDelete = { vm.open(ChoreDialog.Delete(chore)) },
                            )
                        }
                    }
                }
            }
        }
    }

    when (val dialog = s.dialog) {
        null -> Unit
        is ChoreDialog.Add -> AddChoreSheet(
            saving = s.saving,
            error = s.error,
            onDismiss = { vm.open(null) },
            onConfirm = vm::createChore,
        )
        is ChoreDialog.Complete -> CompleteChoreDialog(
            chore = dialog.chore,
            saving = s.saving,
            error = s.error,
            onDismiss = { vm.open(null) },
            onConfirm = { notes -> vm.completeChore(dialog.chore, notes) },
        )
        is ChoreDialog.Delete -> DeleteChoreDialog(
            chore = dialog.chore,
            saving = s.saving,
            error = s.error,
            onDismiss = { vm.open(null) },
            onConfirm = { vm.deleteChore(dialog.chore) },
        )
    }
}

@Composable
private fun CompleteChoreDialog(
    chore: ChoreDto,
    saving: Boolean,
    error: UiError?,
    onDismiss: () -> Unit,
    onConfirm: (notes: String?) -> Unit,
) {
    var notes by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chore_complete)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(chore.name, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text(stringResource(R.string.chore_complete_notes_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = false,
                    minLines = 2,
                )
                ChangeError(error)
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(notes.trim().ifEmpty { null }) }, enabled = !saving) {
                Text(stringResource(R.string.chore_complete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun DeleteChoreDialog(
    chore: ChoreDto,
    saving: Boolean,
    error: UiError?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete)) },
        text = {
            Column {
                Text(stringResource(R.string.delete_chore_confirm, chore.name))
                ChangeError(error)
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !saving,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) {
                Text(stringResource(R.string.delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

// ---------------------------------------------------------------------------
// Chore card
// ---------------------------------------------------------------------------

@Composable
private fun ChoreCard(
    chore: ChoreDto,
    now: Instant,
    onComplete: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    chore.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                chore.next_due_at?.let { due ->
                    val dateStr = localDateLabel(due)
                    Text(
                        stringResource(R.string.chore_due_label, dateStr),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                chore.interval_days?.let { interval ->
                    Text(
                        stringResource(R.string.chore_interval_label, interval),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                chore.last_completed_at?.let { last ->
                    val dateStr = localDateLabel(last)
                    Text(
                        stringResource(R.string.chore_last_done_label, dateStr),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                chore.notes?.let { notes ->
                    if (notes.isNotBlank()) {
                        Text(
                            notes,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Row {
                // Its color shows whether the button is enabled: no tint on the icon.
                IconButton(
                    onClick = onComplete,
                    enabled = chore.canComplete(now),
                    colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                ) {
                    Icon(
                        Icons.Default.AssignmentTurnedIn,
                        contentDescription = stringResource(R.string.chore_complete),
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.delete),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Add Chore bottom sheet
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddChoreSheet(
    saving: Boolean,
    error: UiError?,
    onDismiss: () -> Unit,
    onConfirm: (name: String, notes: String?, intervalDays: Int?, nextDueAt: String?) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var intervalText by remember { mutableStateOf("") }
    var nextDueText by remember { mutableStateOf("") }
    var nameError by remember { mutableStateOf(false) }
    var dateError by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.add_chore),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it; nameError = false },
                label = { Text(stringResource(R.string.chore_name_hint)) },
                isError = nameError,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )

            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text(stringResource(R.string.chore_notes_hint)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                minLines = 2,
            )

            OutlinedTextField(
                value = intervalText,
                onValueChange = { intervalText = it.filter { c -> c.isDigit() } },
                label = { Text(stringResource(R.string.chore_interval_hint)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                ),
            )

            OutlinedTextField(
                value = nextDueText,
                onValueChange = { nextDueText = it; dateError = false },
                isError = dateError,
                label = { Text(stringResource(R.string.chore_next_due_hint)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("YYYY-MM-DD") },
            )

            ChangeError(error)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.cancel))
                }
                Button(
                    onClick = {
                        // Checked here, because offline the server cannot say so until later.
                        nameError = name.isBlank()
                        dateError = !isDayOrEmpty(nextDueText)
                        if (nameError || dateError) return@Button
                        onConfirm(
                            name.trim(),
                            notes.trim().ifEmpty { null },
                            intervalText.toIntOrNull(),
                            nextDueText.trim().ifEmpty { null },
                        )
                    },
                    enabled = !saving,
                    modifier = Modifier.padding(start = 8.dp),
                ) {
                    Text(stringResource(R.string.save))
                }
            }
        }
    }
}
