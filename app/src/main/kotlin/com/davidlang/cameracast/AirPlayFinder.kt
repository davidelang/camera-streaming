package com.davidlang.cameracast

import android.content.Context
import com.henry.kite.airplay.discovery.AirPlayReceiver
import com.henry.kite.airplay.discovery.ReceiverDiscovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Discovers AirPlay receivers. Started only when the sender can load. */
class AirPlayFinder(context: Context) {
    private val discovery = sharedDiscovery(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    @Volatile var receivers: List<AirPlayReceiver> = emptyList()
        private set

    fun start(onUpdate: (List<AirPlayReceiver>) -> Unit) {
        if (job != null) return
        job = scope.launch {
            discovery.receivers().collect { found ->
                receivers = found.filter { it.supportsMirroring }
                onUpdate(receivers)
            }
        }
    }

    fun find(id: String): AirPlayReceiver? =
        receivers.firstOrNull { airPlayReceiverId(it) == id }

    fun refresh() {
        discovery.refresh()
    }

    fun stop() {
        job?.cancel()
        job = null
        scope.cancel()
    }

    companion object {
        // Pinned ReceiverDiscovery registers a Wi-Fi NetworkCallback in init and
        // has no close(). One process instance keeps recreate from stacking callbacks.
        @Volatile
        private var shared: ReceiverDiscovery? = null

        private fun sharedDiscovery(context: Context): ReceiverDiscovery {
            shared?.let { return it }
            synchronized(this) {
                shared?.let { return it }
                return ReceiverDiscovery(context.applicationContext).also { shared = it }
            }
        }
    }
}
