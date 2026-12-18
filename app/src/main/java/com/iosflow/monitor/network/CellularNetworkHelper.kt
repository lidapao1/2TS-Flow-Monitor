package com.iosflow.monitor.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Non-root cellular data (`cmnet` / 4G / 5G) network binder using standard Android
 * [ConnectivityManager.requestNetwork] + [ConnectivityManager.bindProcessToNetwork].
 *
 * Allows China Mobile carrier-gateway zero-SMS one-tap login & silent session renewal
 * to route directly over the physical cellular data interface even while Wi-Fi or a VPN
 * tunnel is active, and always restores the previous process network binding on release.
 */
object CellularNetworkHelper {

    data class CellularBindingState(
        val bound: Boolean,
        val alreadyDefaultCellular: Boolean,
        val network: Network? = null,
        val diagnostic: String = ""
    )

    class InteractiveCellularSession internal constructor(
        private val cm: ConnectivityManager?,
        private val callback: ConnectivityManager.NetworkCallback?
    ) : Closeable {
        internal val closed = AtomicBoolean(false)
        @Volatile
        var isBound: Boolean = false

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            releaseProcessCellularLease(cm, this)
            callback?.let { cb ->
                runCatching { cm?.unregisterNetworkCallback(cb) }
            }
        }
    }

    private val bindingMutex = Mutex()
    private val observerRegistered = AtomicBoolean(false)
    private val leaseLock = Any()
    private val activeLeases = LinkedHashMap<Any, Network>()
    private var savedBaselineBoundNetwork: Network? = null

    private fun acquireProcessCellularLease(
        cm: ConnectivityManager,
        owner: Any,
        cellNetwork: Network
    ): Boolean = synchronized(leaseLock) {
        if (owner is InteractiveCellularSession && owner.closed.get()) return false
        if (activeLeases.isEmpty()) {
            savedBaselineBoundNetwork = runCatching { cm.boundNetworkForProcess }.getOrNull()
        }
        val ok = runCatching { cm.bindProcessToNetwork(cellNetwork) }.getOrDefault(false)
        if (ok) {
            activeLeases[owner] = cellNetwork
        } else if (activeLeases.isEmpty()) {
            savedBaselineBoundNetwork = null
        }
        ok
    }

    private fun releaseProcessCellularLease(cm: ConnectivityManager?, owner: Any) {
        synchronized(leaseLock) {
            val removed = activeLeases.remove(owner) ?: return
            if (cm == null) {
                activeLeases.clear()
                savedBaselineBoundNetwork = null
                return
            }
            val fallback = activeLeases.values.lastOrNull()
            if (fallback != null) {
                if (fallback != removed) {
                    runCatching { cm.bindProcessToNetwork(fallback) }
                }
            } else {
                val restore = savedBaselineBoundNetwork
                savedBaselineBoundNetwork = null
                runCatching { cm.bindProcessToNetwork(restore) }
            }
        }
    }

    fun isDefaultNetworkPureCellular(context: Context): Boolean {
        return runCatching {
            val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
                ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }.getOrDefault(false)
    }

    fun registerNetworkRecoveryObserver(context: Context, onCellularAvailable: () -> Unit) {
        if (!observerRegistered.compareAndSet(false, true)) return
        runCatching {
            val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
                ?: return
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(
                request,
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        runCatching { onCellularAvailable() }
                    }
                }
            )
        }.onFailure {
            observerRegistered.set(false)
        }
    }

    fun acquireInteractiveCellularSession(
        context: Context,
        onStateChanged: (Boolean) -> Unit = {}
    ): InteractiveCellularSession {
        val appCtx = context.applicationContext
        val cm = runCatching { appCtx.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        val defaultCell = isDefaultNetworkPureCellular(appCtx)
        if (cm == null) {
            onStateChanged(false)
            return InteractiveCellularSession(null, null)
        }
        val sessionRef = AtomicReference<InteractiveCellularSession?>(null)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val sess = sessionRef.get()
                if (sess != null && sess.closed.get()) return
                val ownerKey = sess ?: this
                val ok = acquireProcessCellularLease(cm, ownerKey, network)
                if (sess != null) {
                    if (sess.closed.get()) {
                        releaseProcessCellularLease(cm, ownerKey)
                        return
                    }
                    sess.isBound = ok
                }
                onStateChanged(ok || defaultCell)
            }

            override fun onUnavailable() {
                onStateChanged(defaultCell)
            }
        }
        val reqOk = runCatching {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            cm.requestNetwork(req, cb)
            true
        }.getOrDefault(false)
        val session = InteractiveCellularSession(
            cm = cm,
            callback = if (reqOk) cb else null
        )
        sessionRef.set(session)
        if (defaultCell) {
            onStateChanged(true)
        }
        return session
    }

    suspend fun <T> withCellularBinding(
        context: Context,
        timeoutMs: Long = 4_500L,
        block: suspend (CellularBindingState) -> T
    ): T = bindingMutex.withLock {
        val appCtx = context.applicationContext
        val cm = runCatching { appCtx.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        val defaultIsCell = isDefaultNetworkPureCellular(appCtx)
        if (cm == null) {
            return@withLock block(
                CellularBindingState(
                    bound = false,
                    alreadyDefaultCellular = false,
                    diagnostic = "cm_unavailable"
                )
            )
        }

        val leaseToken = Any()
        val deferredNet = CompletableDeferred<Network?>()
        var registeredCallback: ConnectivityManager.NetworkCallback? = null

        val requestError = runCatching {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!deferredNet.isCompleted) {
                        deferredNet.complete(network)
                    }
                }

                override fun onUnavailable() {
                    if (!deferredNet.isCompleted) {
                        deferredNet.complete(null)
                    }
                }
            }
            registeredCallback = cb
            cm.requestNetwork(req, cb)
        }.exceptionOrNull()

        var didBindProcess = false
        try {
            val cellNet = if (requestError == null) {
                withTimeoutOrNull(timeoutMs) { deferredNet.await() }
            } else {
                null
            }
            val bindOk = if (cellNet != null) {
                acquireProcessCellularLease(cm, leaseToken, cellNet).also {
                    didBindProcess = it
                }
            } else {
                false
            }
            val diag = buildString {
                append("bound=").append(bindOk)
                append(",defaultCell=").append(defaultIsCell)
                append(",hasNet=").append(cellNet != null)
                if (requestError != null) {
                    append(",err=").append(requestError.javaClass.simpleName)
                }
            }
            block(
                CellularBindingState(
                    bound = bindOk || defaultIsCell,
                    alreadyDefaultCellular = defaultIsCell,
                    network = cellNet,
                    diagnostic = diag
                )
            )
        } finally {
            withContext(NonCancellable) {
                if (didBindProcess) {
                    releaseProcessCellularLease(cm, leaseToken)
                }
                registeredCallback?.let { cb ->
                    runCatching { cm.unregisterNetworkCallback(cb) }
                }
            }
        }
    }
}
