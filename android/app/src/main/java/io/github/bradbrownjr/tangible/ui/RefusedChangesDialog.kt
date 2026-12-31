package io.github.bradbrownjr.tangible.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.bradbrownjr.tangible.R
import io.github.bradbrownjr.tangible.data.localDateLabel
import io.github.bradbrownjr.tangible.data.sync.REFUSED_UNREADABLE
import io.github.bradbrownjr.tangible.data.sync.RefusedChange

/**
 * Lists offline changes the server refused. They are deleted when it closes, so
 * only its button closes it, and the text can be selected to copy a lost chore.
 */
@Composable
fun RefusedChangesDialog(changes: List<RefusedChange>, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.refused_title)) },
        text = {
            SelectionContainer {
                Column(
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    Text(stringResource(R.string.refused_intro))
                    changes.forEach { RefusedChangeRow(it) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
        },
    )
}

@Composable
private fun RefusedChangeRow(change: RefusedChange) {
    val payload = change.payload
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title(change),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(reason(change))
        payload.notes?.let { Text(it) }
        if (change.type == "CREATE_CHORE") {
            payload.interval_days?.let { Text(stringResource(R.string.chore_interval_label, it)) }
            payload.next_due_at?.let {
                Text(stringResource(R.string.chore_due_label, localDateLabel(it)))
            }
        }
    }
}

@Composable
private fun title(change: RefusedChange): String {
    // Shopping changes saved by versions before 0.25.99 have no name.
    val name = change.payload.name ?: stringResource(R.string.refused_unnamed)
    return when (change.type) {
        "PURCHASE_SHOPPING_ITEM" -> stringResource(R.string.refused_purchase, name)
        "RESTOCK_DEPLETED_ITEM" -> stringResource(R.string.refused_restock, name)
        "CREATE_CHORE" -> stringResource(R.string.refused_chore, name)
        "COMPLETE_CHORE" -> stringResource(R.string.refused_complete_chore, name)
        "COMPLETE_TASK" -> stringResource(R.string.refused_complete_task, name)
        else -> name
    }
}

@Composable
private fun reason(change: RefusedChange): String = when {
    change.status == REFUSED_UNREADABLE -> stringResource(R.string.refused_reason_unreadable)
    change.status == 403 -> stringResource(R.string.refused_reason_no_access)
    change.status == 409 && change.type == "COMPLETE_CHORE" ->
        stringResource(R.string.refused_reason_not_due)
    change.status == 404 -> stringResource(
        if (change.type == "CREATE_CHORE") R.string.refused_reason_collection_deleted
        else R.string.refused_reason_deleted
    )
    else -> stringResource(
        R.string.refused_reason_other,
        change.detail?.takeIf { it.isNotBlank() } ?: "HTTP ${change.status}",
    )
}
