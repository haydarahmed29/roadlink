package app.roadlink.connectivity

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import app.roadlink.core.mesh.Endpoint
import app.roadlink.core.mesh.Transport
import app.roadlink.core.wire.Wire
import java.io.DataInputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Carries mesh packets over Bluetooth Classic RFCOMM between phones that are already paired in
 * system settings. This is a data link between phones and has nothing to do with headset audio.
 * Callers must hold BLUETOOTH_CONNECT on Android 12 and later.
 */
@SuppressLint("MissingPermission")
class BluetoothTransport(
    context: Context,
    private val onPacket: (ByteArray, Endpoint) -> Unit,
    private val onLinkUp: (Endpoint.Bluetooth) -> Unit,
) : Transport {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val connections = ConcurrentHashMap<String, Connection>()
    private var server: BluetoothServerSocket? = null
    @Volatile private var closed = false

    val isSupported get() = adapter != null
    val isEnabled get() = adapter?.isEnabled == true

    data class Paired(val mac: String, val name: String)

    fun pairedPhones(): List<Paired> = try {
        adapter?.bondedDevices.orEmpty()
            .filter { it.bluetoothClass?.majorDeviceClass == android.bluetooth.BluetoothClass.Device.Major.PHONE }
            .map { Paired(it.address, it.name ?: it.address) }
    } catch (_: SecurityException) {
        emptyList()
    }

    fun listen() {
        val a = adapter ?: return
        val socket = try {
            a.listenUsingRfcommWithServiceRecord("ROADLINK", SERVICE)
        } catch (_: IOException) {
            return
        } catch (_: SecurityException) {
            return
        }
        server = socket
        thread("roadlink-bt-accept") {
            while (!closed) {
                val client = try { socket.accept() } catch (_: IOException) { break }
                adopt(client)
            }
        }
    }

    /** Result arrives through [onLinkUp] or [onFailed]. */
    fun connect(mac: String, onFailed: () -> Unit) {
        val device: BluetoothDevice = runCatching { adapter?.getRemoteDevice(mac) }.getOrNull() ?: return onFailed()
        if (connections.containsKey(mac)) return
        thread("roadlink-bt-connect") {
            var socket: BluetoothSocket? = null
            try {
                socket = device.createRfcommSocketToServiceRecord(SERVICE)
                socket.connect()
                adopt(socket)
            } catch (_: IOException) {
                runCatching { socket?.close() }
                onFailed()
            } catch (_: SecurityException) {
                onFailed()
            }
        }
    }

    private fun adopt(socket: BluetoothSocket) {
        val mac = socket.remoteDevice.address
        val connection = Connection(mac, socket)
        connections.put(mac, connection)?.close()
        connection.start()
        onLinkUp(Endpoint.Bluetooth(mac))
    }

    override fun canSend(endpoint: Endpoint) = endpoint is Endpoint.Bluetooth

    override fun send(endpoint: Endpoint, data: ByteArray) {
        connections[(endpoint as Endpoint.Bluetooth).mac]?.enqueue(data)
    }

    override fun close() {
        closed = true
        runCatching { server?.close() }
        connections.values.forEach { it.close() }
        connections.clear()
    }

    private inner class Connection(val mac: String, val socket: BluetoothSocket) {
        // RFCOMM is reliable and can stall. Old voice is worthless, so a full queue drops it.
        private val queue = ArrayBlockingQueue<ByteArray>(24)
        @Volatile private var open = true

        fun enqueue(data: ByteArray) {
            if (!queue.offer(data)) { queue.poll(); queue.offer(data) }
        }

        fun start() {
            thread("roadlink-bt-write") {
                try {
                    val out = socket.outputStream
                    while (open) {
                        val data = queue.poll(1, TimeUnit.SECONDS) ?: continue
                        out.write(byteArrayOf((data.size shr 8).toByte(), data.size.toByte()) + data)
                    }
                } catch (_: IOException) {
                } finally { close() }
            }
            thread("roadlink-bt-read") {
                val from = Endpoint.Bluetooth(mac)
                try {
                    val input = DataInputStream(socket.inputStream.buffered())
                    while (open) {
                        val size = input.readUnsignedShort()
                        if (size !in Wire.HEADER..Wire.MAX_PACKET) break
                        onPacket(ByteArray(size).also(input::readFully), from)
                    }
                } catch (_: IOException) {
                } finally { close() }
            }
        }

        fun close() {
            open = false
            connections.remove(mac, this)
            runCatching { socket.close() }
        }
    }

    private fun thread(name: String, block: () -> Unit) = Thread(block, name).apply { isDaemon = true; start() }

    private companion object {
        val SERVICE: UUID = UUID.fromString("6f3b1b52-52a4-4c1e-9a6e-0d5a7f2c91b3")
    }
}
