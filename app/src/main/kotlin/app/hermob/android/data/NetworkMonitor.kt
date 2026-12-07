package app.hermob.android.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What Android says about the default network. Only a hint for when to retry: whether the
 * gateway is reachable is decided by actually dialling it.
 */
class NetworkMonitor(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    private val onlineFlow = MutableStateFlow(manager?.activeNetwork != null)
    val online: StateFlow<Boolean> = onlineFlow

    private val availableFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** One tick each time a default network appears or is replaced (Wi-Fi to mobile data, VPN up). */
    val available: SharedFlow<Unit> = availableFlow

    init {
        try {
            manager?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    onlineFlow.value = true
                    availableFlow.tryEmit(Unit)
                }

                // For the default-network callback this fires only when no replacement network exists.
                override fun onLost(network: Network) {
                    onlineFlow.value = false
                }
            })
        } catch (e: RuntimeException) {
            // Without the callback the link falls back to its timer.
            onlineFlow.value = true
        }
    }
}
