package io.github.bradbrownjr.tangible.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.bradbrownjr.tangible.R
import io.github.bradbrownjr.tangible.data.remote.ServerStatus
import io.github.bradbrownjr.tangible.data.remote.isUnreachable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.transform
import java.time.Instant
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

/**
 * The time, again each minute and when the app is opened again. Without a server
 * nothing else tells a screen that a chore has become due.
 */
@Composable
internal fun rememberNow(): Instant {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(Instant.now(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = Instant.now()
                delay(60.seconds)
            }
        }
    }
    return now
}

/** Runs [send] and gives the reason if it failed. */
internal suspend fun failureOf(send: suspend () -> Unit): UiError? = try {
    send()
    null
} catch (e: CancellationException) {
    throw e
} catch (t: Throwable) {
    t.toUiError()
}

/** Shows why a change failed, then forgets it. */
@Composable
internal fun rememberErrorSnackbar(error: UiError?, onShown: () -> Unit): SnackbarHostState =
    remember { SnackbarHostState() }.also { it.ShowOnce(error?.changeText(), onShown) }

/** Tells that a new chore waits for the server, because it is not on the list until then. */
@Composable
internal fun rememberAddedLaterSnackbar(name: String?, onShown: () -> Unit): SnackbarHostState =
    remember { SnackbarHostState() }.also { it.ShowOnce(name?.addedLaterText(), onShown) }

@Composable
internal fun String.addedLaterText() = stringResource(R.string.chore_added_later, this)

@Composable
internal fun SnackbarHostState.ShowOnce(text: String?, onShown: () -> Unit) {
    LaunchedEffect(text) {
        if (text != null) {
            showSnackbar(text)
            onShown()
        }
    }
}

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
