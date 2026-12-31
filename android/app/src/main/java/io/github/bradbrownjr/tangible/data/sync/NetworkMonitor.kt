package io.github.bradbrownjr.tangible.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.bradbrownjr.tangible.data.remote.ServerStatus
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tells [ServerStatus] when the phone gets or loses a network, and starts the
 * MutationDrainerWorker whenever it gets one.
 *
 * Inject this into Application.onCreate (TangibleApp) to start the callback.
 */
@Singleton
class NetworkMonitor @Inject constructor(
    @ApplicationContext context: Context,
    status: ServerStatus,
) {
    init {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        // The callback says nothing when there is no network to begin with.
        status.networkChanged(available = cm.activeNetwork != null)
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                status.networkChanged(available = true)
                MutationDrainerWorker.enqueue(context)
            }

            override fun onLost(network: Network) = status.networkChanged(available = false)
        })
    }
}
