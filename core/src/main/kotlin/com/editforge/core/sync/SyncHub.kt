package com.editforge.core.sync

import com.editforge.core.Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

data class PeerInfo(val device: String, val name: String, val address: String)

/**
 * Keeps this device's [Workspace] in sync with every connected device, live.
 *
 * The PC usually runs the server ([listen]) and phones connect to it ([connect]); the protocol is
 * symmetric, and the PC relays edits between phones, so any number of devices can work on the same
 * project at once. New edits go out the moment they are made; a device that was offline catches up
 * on reconnect.
 */
class SyncHub(
    private val workspace: Workspace,
    private val deviceName: String,
    /** Pairing code: the server only accepts clients that know it; clients send it. */
    private val code: String,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connections = CopyOnWriteArrayList<Connection>()
    private val _peers = MutableStateFlow<List<PeerInfo>>(emptyList())
    val peers: StateFlow<List<PeerInfo>> = _peers.asStateFlow()

    private val _status = MutableStateFlow("Not connected")
    val status: StateFlow<String> = _status.asStateFlow()

    private var server: ServerSocket? = null
    private var clientJob: Job? = null

    private val listener = Workspace.Listener { projectId, ops, source ->
        val msg = Msg.Ops(projectId, ops)
        connections.filter { it !== source && it.ready }.forEach { it.send(msg) }
    }

    init { workspace.addListener(listener) }

    /** Accept devices on [port]. Returns the port actually bound (pass 0 for any free port). */
    fun listen(port: Int = Msg.DEFAULT_PORT): Int {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port))
        server = ss
        _status.value = "Waiting for devices"
        scope.launch {
            while (isActive && !ss.isClosed) {
                val socket = runCatching { ss.accept() }.getOrNull() ?: break
                launch { Connection(socket, isServer = true).run() }
            }
        }
        return ss.localPort
    }

    @Volatile private var clientCode = code

    /** Connect to a server and stay connected: retries every few seconds if the link drops. */
    fun connect(host: String, port: Int = Msg.DEFAULT_PORT, pairCode: String = code) {
        clientCode = pairCode
        clientJob?.cancel()
        clientJob = scope.launch {
            while (isActive) {
                _status.value = "Connecting to $host…"
                val result = runCatching {
                    val socket = Socket()
                    socket.connect(InetSocketAddress(host, port), 5_000)
                    Connection(socket, isServer = false).run()
                }
                val rejected = result.exceptionOrNull() as? Rejected
                if (rejected != null) {
                    _status.value = "Refused: ${rejected.message}"
                    return@launch
                }
                _status.value = "Lost connection to $host, retrying…"
                delay(3_000)
            }
        }
    }

    fun disconnect() {
        clientJob?.cancel()
        clientJob = null
        connections.forEach { it.close() }
        _status.value = "Not connected"
    }

    override fun close() {
        workspace.removeListener(listener)
        runCatching { server?.close() }
        connections.forEach { it.close() }
        scope.cancel()
    }

    private class Rejected(reason: String) : Exception(reason)

    private inner class Connection(private val socket: Socket, private val isServer: Boolean) {
        private val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
        private val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
        @Volatile var ready = false
        private var peer: PeerInfo? = null

        fun send(m: Msg) {
            synchronized(writer) {
                runCatching { writer.write(Msg.encode(m)); writer.write("\n"); writer.flush() }
                    .onFailure { close() }
            }
        }

        fun close() = runCatching { socket.close() }

        fun run() {
            socket.tcpNoDelay = true
            socket.soTimeout = 45_000
            connections += this
            val pinger = scope.launch { while (isActive) { delay(15_000); send(Msg.Ping) } }
            try {
                if (!isServer) send(Msg.Hello(workspace.deviceId, deviceName, clientCode))
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    handle(Msg.decode(line))
                }
            } catch (e: java.io.IOException) {
                // Link dropped or closed on shutdown: a normal disconnect. The client side reconnects.
                if (!isServer) throw e
            } catch (e: kotlinx.serialization.SerializationException) {
                // Not an EditForge peer (or a newer protocol we can't read): drop the connection.
                if (!isServer) throw e
            } finally {
                pinger.cancel()
                connections -= this
                close()
                peer?.let { p -> _peers.update { it - p } }
                if (_peers.value.isEmpty()) _status.value = if (server != null) "Waiting for devices" else "Not connected"
            }
        }

        private fun handle(m: Msg) {
            when (m) {
                is Msg.Hello -> {
                    if (!isServer) return
                    if (m.protocol != Msg.PROTOCOL) { send(Msg.Reject("Update EditForge on both devices")); close(); return }
                    if (m.code != code) { send(Msg.Reject("Wrong pairing code")); close(); return }
                    send(Msg.Welcome(workspace.deviceId, deviceName))
                    onPeer(PeerInfo(m.device, m.name, socket.inetAddress.hostAddress ?: "?"))
                }
                is Msg.Welcome -> if (!isServer) onPeer(PeerInfo(m.device, m.name, socket.inetAddress.hostAddress ?: "?"))
                is Msg.Reject -> throw Rejected(m.reason)
                is Msg.Have -> if (ready) {
                    // Send everything the peer is missing, for every project either side knows.
                    (workspace.projectIds() + m.projects.keys).forEach { id ->
                        val missing = workspace.doc(id).opsSince(m.projects[id].orEmpty())
                        missing.chunked(500).forEach { send(Msg.Ops(id, it)) }
                    }
                }
                is Msg.Ops -> if (ready) workspace.ingest(m.project, m.ops, source = this)
                Msg.Ping -> Unit
            }
        }

        private fun onPeer(p: PeerInfo) {
            peer = p
            ready = true
            _peers.update { it + p }
            _status.value = "Connected: " + _peers.value.joinToString { it.name }
            send(Msg.Have(workspace.projectIds().associateWith { workspace.doc(it).versions() }))
        }
    }
}
