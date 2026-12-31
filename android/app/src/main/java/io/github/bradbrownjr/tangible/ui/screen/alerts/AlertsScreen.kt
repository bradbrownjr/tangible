package io.github.bradbrownjr.tangible.ui.screen.alerts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.bradbrownjr.tangible.R
import io.github.bradbrownjr.tangible.data.localDateLabel
import io.github.bradbrownjr.tangible.data.remote.DueAlertDto
import io.github.bradbrownjr.tangible.data.remote.ServerStatus
import io.github.bradbrownjr.tangible.data.repo.AlertRepository
import io.github.bradbrownjr.tangible.data.repo.MAX_ALERT_DAYS
import io.github.bradbrownjr.tangible.data.repo.isOverdue
import io.github.bradbrownjr.tangible.data.repo.within
import io.github.bradbrownjr.tangible.ui.LoadErrorMessage
import io.github.bradbrownjr.tangible.ui.OfflineBanner
import io.github.bradbrownjr.tangible.ui.UiError
import io.github.bradbrownjr.tangible.ui.backOnline
import io.github.bradbrownjr.tangible.ui.failureOf
import io.github.bradbrownjr.tangible.ui.rememberNow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject

// ── ViewModel ─────────────────────────────────────────────────────────────────

data class AlertsUi(
    /** For the chosen number of days. Null if no alerts were ever saved. */
    val alerts: List<DueAlertDto>? = null,
    val loading: Boolean = false,
    /** Why the last refresh failed. Only matters where nothing is saved. */
    val loadError: UiError? = null,
    val withinDays: Int = 30,
    val selectedKind: String? = null,
)

@HiltViewModel
class AlertsViewModel @Inject constructor(
    private val repo: AlertRepository,
    serverStatus: ServerStatus,
) : ViewModel() {
    private val _state = MutableStateFlow(AlertsUi())
    val state: StateFlow<AlertsUi> = _state.asStateFlow()

    /** The saved alerts, for all days. */
    private var saved: List<DueAlertDto>? = null
    private var refreshJob: Job? = null

    init {
        viewModelScope.launch {
            repo.observe().collect { alerts ->
                saved = alerts
                show()
            }
        }
        viewModelScope.launch { serverStatus.backOnline.collect { refresh() } }
        refresh()
    }

    /** The days count from now, so this has to be done again as time passes. */
    fun show() = _state.update { it.copy(alerts = saved?.within(it.withinDays)) }

    fun refresh() {
        refreshJob?.cancel()
        _state.update { it.copy(loading = true, loadError = null) }
        refreshJob = viewModelScope.launch {
            val failure = failureOf { repo.refresh() }
            _state.update { it.copy(loading = false, loadError = failure) }
        }
    }

    fun setWithinDays(days: Int) {
        _state.update { it.copy(withinDays = days) }
        show()
    }

    fun setKindFilter(kind: String?) = _state.update { it.copy(selectedKind = kind) }
}

// ── Screen ────────────────────────────────────────────────────────────────────

private val KIND_LABEL_RES = mapOf(
    "maintenance_due" to R.string.alert_maintenance,
    "chore_due"       to R.string.alert_chore,
    "task_due"        to R.string.alert_task,
    "item_use_by"     to R.string.alert_use_by,
    "item_expires"    to R.string.alert_expires,
    "lot_use_by"      to R.string.alert_package,
    "low_stock"       to R.string.alert_low_stock,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlertsScreen(
    onBack: () -> Unit,
    showBackButton: Boolean = true,
    vm: AlertsViewModel = hiltViewModel(),
) {
    val s by vm.state.collectAsState()
    val now = rememberNow()
    LaunchedEffect(now) { vm.show() }
    val alerts = s.alerts.orEmpty()
    // The chosen kind too, or its button would be gone when its last alert is.
    val allKinds = (alerts.map { it.kind } + listOfNotNull(s.selectedKind)).distinct().sorted()
    val visibleAlerts = (if (s.selectedKind == null) alerts
                         else alerts.filter { it.kind == s.selectedKind })
        .sortedWith(compareBy({ !it.isOverdue(now) }, { it.due_at ?: "" }))

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.alerts)) },
                    navigationIcon = {
                        if (showBackButton) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.cd_back),
                                )
                            }
                        }
                    },
                    actions = {
                        OutlinedButton(
                            onClick = vm::refresh,
                            enabled = !s.loading,
                            modifier = Modifier.padding(end = 8.dp),
                        ) {
                            if (s.loading) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Text(stringResource(R.string.refresh))
                            }
                        }
                    },
                )
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    ) {
                        listOf(7, 14, 30, 60, MAX_ALERT_DAYS).forEach { days ->
                            FilterChip(
                                selected = s.withinDays == days,
                                onClick = { vm.setWithinDays(days) },
                                label = { Text("${days}d") },
                            )
                        }
                    }
                }
                OfflineBanner()
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Kind filter chips
            if (allKinds.isNotEmpty()) {
                item {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        FilterChip(
                            selected = s.selectedKind == null,
                            onClick = { vm.setKindFilter(null) },
                            label = { Text(stringResource(R.string.all)) },
                        )
                        allKinds.forEach { kind ->
                            val label = KIND_LABEL_RES[kind]?.let { stringResource(it) } ?: kind
                            FilterChip(
                                selected = s.selectedKind == kind,
                                onClick = { vm.setKindFilter(if (s.selectedKind == kind) null else kind) },
                                label = { Text(label) },
                            )
                        }
                    }
                }
                item { HorizontalDivider() }
            }

            // Loading / empty / list
            if (s.alerts == null && s.loadError != null) {
                item { LoadErrorMessage(s.loadError!!, onRetry = vm::refresh, Modifier.fillMaxWidth()) }
            } else if (s.alerts == null) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) { CircularProgressIndicator() }
                }
            } else if (visibleAlerts.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.no_alerts, s.withinDays),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(visibleAlerts, key = { it.id }) { alert ->
                    AlertCard(alert, now)
                }
            }
        }
    }
}

@Composable
private fun AlertCard(alert: DueAlertDto, now: Instant) {
    val isOverdue = alert.isOverdue(now)
    val kindLabel = KIND_LABEL_RES[alert.kind]?.let { stringResource(it) } ?: alert.kind
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = alert.title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = kindLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!alert.due_at.isNullOrBlank()) {
                Text(
                    text = if (isOverdue) stringResource(R.string.alert_overdue, localDateLabel(alert.due_at!!))
                           else stringResource(R.string.alert_due, localDateLabel(alert.due_at!!)),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isOverdue) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!alert.details.isNullOrBlank()) {
                Text(
                    text = alert.details!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
