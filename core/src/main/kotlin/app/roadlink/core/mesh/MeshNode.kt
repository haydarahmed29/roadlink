package app.roadlink.core.mesh

import app.roadlink.core.channel.ChannelKeys
import app.roadlink.core.wire.Beacon
import app.roadlink.core.wire.PeerId
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Delivers datagrams for one family of [Endpoint]s. Implementations must not block for long. */
interface Transport {
    fun canSend(endpoint: Endpoint): Boolean
    fun send(endpoint: Endpoint, data: ByteArray)
    fun close()
}

/**
 * Runs a [MeshEngine] on its own thread. Every public method may be called from any thread;
 * events are delivered on the mesh thread and must be handled quickly.
 */
class MeshNode(
    val self: PeerId,
    name: String,
    private val keys: ChannelKeys,
    config: MeshConfig = MeshConfig(),
    private val onEvent: (MeshEvent) -> Unit,
) {
    private val executor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "roadlink-mesh").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }
    }
    private val transports = java.util.concurrent.CopyOnWriteArrayList<Transport>()
    private val _snapshot = MutableStateFlow(MeshSnapshot())
    val snapshot: StateFlow<MeshSnapshot> = _snapshot.asStateFlow()
    private var displayName = name

    private val engine = MeshEngine(
        self, name, keys,
        send = { ep, data -> transports.firstOrNull { it.canSend(ep) }?.send(ep, data) },
        emit = { event ->
            onEvent(event)
            if (event !is MeshEvent.Voice) dirty = true
        },
        config = config,
    )
    private var dirty = false
    private var ticks = 0

    init {
        executor.scheduleWithFixedDelay({
            guarded {
                engine.tick(now())
                if (dirty || ++ticks % 5 == 0) publish()
            }
        }, TICK, TICK, TimeUnit.MILLISECONDS)
    }

    fun attach(transport: Transport) { transports.add(transport) }
    fun detach(transport: Transport) { transports.remove(transport) }

    /** Entry point for transports. [data] must not be reused by the caller. */
    fun receive(data: ByteArray, from: Endpoint) = post { engine.onPacket(data, from, now()) }

    fun addCandidate(endpoint: Endpoint, peer: PeerId?, pinned: Boolean = false) =
        post { engine.addCandidate(endpoint, peer, now(), pinned) }

    fun removeLink(linkId: String) = post { engine.removeLink(linkId) }
    fun reconnectNow() = post { engine.reconnectNow(now()) }
    fun rename(name: String) = post { displayName = name; engine.rename(name, now()) }

    /** Blocks for the few microseconds the mesh thread needs. False when the channel is busy. */
    fun requestFloor(): Boolean {
        val result = CompletableFuture<Boolean>()
        try {
            executor.execute { result.complete(runCatching { engine.requestFloor(now()) }.getOrDefault(false)); publish() }
            return result.get(300, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            return false
        } catch (_: java.util.concurrent.TimeoutException) {
            post { engine.releaseFloor() }
            return false
        }
    }

    fun releaseFloor() = post { engine.releaseFloor(); publish() }
    fun sendVoice(payload: ByteArray, last: Boolean) = post { engine.sendVoice(payload, last) }

    fun beacon(port: Int): Beacon = Beacon.create(self, keys.tag, port, displayName, keys.discoveryKey)

    fun shutdown() {
        post {
            engine.leave()
            transports.forEach { runCatching { it.close() } }
            transports.clear()
        }
        executor.shutdown()
        executor.awaitTermination(500, TimeUnit.MILLISECONDS)
    }

    private fun publish() {
        dirty = false
        _snapshot.value = engine.snapshot()
    }

    private fun post(block: () -> Unit) {
        try {
            executor.execute { guarded(block) }
        } catch (_: RejectedExecutionException) {
            // Shutting down.
        }
    }

    /** One bad packet or a failing socket must not kill the mesh thread. */
    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            System.err.println("roadlink mesh: $e")
        }
    }

    companion object {
        private const val TICK = 100L
        fun now(): Long = System.nanoTime() / 1_000_000
    }
}
