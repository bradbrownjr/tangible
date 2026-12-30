package io.github.bradbrownjr.tangible.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import io.github.bradbrownjr.tangible.data.auth.SessionStore
import io.github.bradbrownjr.tangible.data.sync.MutationQueue
import io.github.bradbrownjr.tangible.data.sync.RefusedChange
import javax.inject.Inject

@HiltViewModel
class RootViewModel @Inject constructor(
    session: SessionStore,
    private val mutations: MutationQueue,
) : ViewModel() {
    val loggedIn: Flow<Boolean> = session.token.map { !it.isNullOrBlank() }

    /** Offline changes the server refused, which the user has not seen yet. */
    val refusedChanges: Flow<List<RefusedChange>> = mutations.refused

    fun dismissRefused(changes: List<RefusedChange>) {
        viewModelScope.launch { mutations.dismiss(changes) }
    }
}
