package io.github.bradbrownjr.tangible.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.bradbrownjr.tangible.R
import io.github.bradbrownjr.tangible.data.remote.ServerStatus
import io.github.bradbrownjr.tangible.data.remote.isUnreachable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.transform
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

/**
 * Emits each time the server can be reached again, so that a screen can refresh.
 * Not more often than every 15 seconds: if some requests work and others don't,
 * each refresh would otherwise start the next one.
 */
val ServerStatus.backOnline: Flow<Unit>
    get() = returns.drop(1).transform {
        emit(Unit)
        delay(15.seconds)
    }

@HiltViewModel
class OfflineBannerViewModel @Inject constructor(status: ServerStatus) : ViewModel() {
    val offline = status.offline
}

/** Goes at the top of every screen that shows saved data. Empty while the server answers. */
@Composable
fun OfflineBanner(
    @StringRes text: Int = R.string.offline_banner,
    vm: OfflineBannerViewModel = hiltViewModel(),
) {
    val offline by vm.offline.collectAsState()
    if (offline) OfflineBannerText(text)
}

@Composable
internal fun OfflineBannerText(@StringRes text: Int) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Text(
            stringResource(text),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/** Why something failed. [unreachable] means the server never answered. */
data class UiError(val unreachable: Boolean, val message: String?)

fun Throwable.toUiError() = UiError(isUnreachable(), message)

/** For a failed change. */
@Composable
fun UiError.changeText(): String =
    if (unreachable) stringResource(R.string.offline_not_saved)
    else message ?: stringResource(R.string.error_generic)

/** Why a change failed, for in the dialog or sheet where it was made. */
@Composable
fun ChangeError(error: UiError?) {
    if (error == null) return
    Text(
        error.changeText(),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(top = 8.dp),
    )
}

/** In place of a list or page that could not be loaded and has no saved copy. */
@Composable
fun LoadErrorMessage(error: UiError, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            if (error.unreachable) stringResource(R.string.offline_nothing_saved)
            else error.message ?: stringResource(R.string.error_generic),
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
        OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}
