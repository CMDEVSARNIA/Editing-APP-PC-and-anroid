package com.editforge.core.sync

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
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
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

data class PeerInfo(val device: String, val name: String, val address: String)

/** A media file on its way to this device. */
data class Transfer(val sha: String, val name: String, val received: Long, val total: Long)

/**
 * Keeps this device's [Workspace] in sync with every connected device, live, and fetches the media
 * files its projects use.
 *
 * The PC usually runs the server ([listen]) and phones connect to it ([connect]); the protocol is
 * symmetric, and the PC relays edits between phones, so any number of devices can work on the same
 * project at once. New edits go out the moment they are made; a device that was offline catches up
 * on reconnect. Media missing here is requested from one peer at a time and resumes after a drop.
 */
class SyncHub(
    private val workspace: Workspace,
    private val deviceName: String,
    /** Pairing code: the server only accepts clients that know it; clients send it. */
    private val code: String,
    private val media: MediaStore? = null,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connections = CopyOnWriteArrayList<Connection>()
    private val _peers = MutableStateFlow<List<PeerInfo>>(emptyList())
    val peers: StateFlow<List<PeerInfo>> = _peers.asStateFlow()

    private val _status = MutableStateFlow("Not connected")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _transfers = MutableStateFlow<Map<String, Transfer>>(emptyMap())
    /** Media downloads in progress, by sha256. */
    val transfers: StateFlow<Map<String, Transfer>> = _transfers.asStateFlow()

    /** sha → the connection we asked, and which peers already said they don't have it. */
    private val inFlight = ConcurrentHashMap<String, Connection>()
    private val refusedBy = ConcurrentHashMap<String, MutableSet<Connection>>()

    private var server: ServerSocket? = null
    private var clientJob: Job? = null

    private val listener = Workspace.Listener { projectId, ops, source ->
        val msg = Msg.Ops(projectId, ops)
        connections.filter { it !== source && it.ready }.forEach { it.send(msg) }
        if (ops.any { it.entity.startsWith("media:") }) requestMissingMedia()
    }

    init {
        workspace.addListener(listener)
        // Retry media nobody had yet (e.g. the PC is still fetching it from another phone).
        if (media != null) scope.launch { while (isActive) { delay(3_000); refusedBy.clear(); requestMissingMedia() } }
    }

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

    /** Media used by any project that this device doesn't have: ask a peer for each. */
    fun requestMissingMedia() {
        val store = media ?: return
        val ready = connections.filter { it.ready }
        if (ready.isEmpty()) return
        for (id in workspace.projectIds()) {
            for (m in workspace.doc(id).entitiesOf("media").values) {
                val sha = (m["sha256"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                if (!MediaStore.isSha(sha) || inFlight.containsKey(sha) || store.has(sha)) continue
                val asked = refusedBy[sha].orEmpty()
                val peer = ready.firstOrNull { it !in asked } ?: continue
                if (inFlight.putIfAbsent(sha, peer) != null) continue
                val name = (m["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "Media"
                val total = (m["size"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() ?: 0L
                val have = store.partialSize(sha)
                _transfers.update { it + (sha to Transfer(sha, name, have, total)) }
                peer.send(Msg.WantMedia(sha, have))
            }
        }
    }

    private fun mediaExt(sha: String): String {
        for (id in workspace.projectIds()) {
            workspace.doc(id).entitiesOf("media").values.firstOrNull {
                (it["sha256"] as? kotlinx.serialization.json.JsonPrimitive)?.content == sha
            }?.let { return (it["ext"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "bin" }
        }
        return "bin"
    }

    private class Rejected(reason: String) : Exception(reason)

    private inner class Connection(private val socket: Socket, private val isServer: Boolean) {
        private val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 1 shl 16))
        private val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 1 shl 16))
        @Volatile var ready = false
        private var peer: PeerInfo? = null
        private val uploads = ConcurrentHashMap<String, Job>()

        fun send(m: Msg) = frame(Msg.FRAME_MSG, Msg.encode(m).toByteArray(Charsets.UTF_8))

        private fun frame(kind: Byte, payload: ByteArray) {
            synchronized(output) {
                runCatching {
                    output.writeByte(kind.toInt()); output.writeInt(payload.size); output.write(payload); output.flush()
                }.onFailure { close() }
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
                    val kind = input.readByte()
                    val len = input.readInt()
                    if (len < 0 || len > Msg.MAX_FRAME) throw IOException("bad frame")
                    val payload = ByteArray(len).also { input.readFully(it) }
                    when (kind) {
                        Msg.FRAME_MSG -> handle(Msg.decode(String(payload, Charsets.UTF_8)))
                        Msg.FRAME_CHUNK -> if (ready) onChunk(MediaChunk.decode(payload))
                    }
                }
            } catch (e: IOException) {
                // Link dropped or closed on shutdown: a normal disconnect. The client side reconnects.
                if (!isServer) throw e
            } catch (e: kotlinx.serialization.SerializationException) {
                // Not an EditForge peer (or a protocol we can't read): drop the connection.
                if (!isServer) throw e
            } finally {
                pinger.cancel()
                uploads.values.forEach { it.cancel() }
                connections -= this
                close()
                // Downloads from this peer resume from their .part file with the next peer.
                inFlight.entries.removeIf { it.value === this }
                refusedBy.values.forEach { it.remove(this) }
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
                is Msg.WantMedia -> if (ready) upload(m.sha, m.offset)
                is Msg.NoMedia -> {
                    if (inFlight.remove(m.sha, this)) {
                        refusedBy.getOrPut(m.sha) { java.util.Collections.newSetFromMap(ConcurrentHashMap()) } += this
                        requestMissingMedia()
                    }
                }
                Msg.Ping -> Unit
            }
        }

        private fun upload(sha: String, offset: Long) {
            val file = media?.file(sha)
            if (file == null || offset < 0 || offset > file.length()) { send(Msg.NoMedia(sha)); return }
            uploads[sha]?.cancel()
            uploads[sha] = scope.launch {
                val total = file.length()
                java.io.RandomAccessFile(file, "r").use { raf ->
                    raf.seek(offset)
                    var pos = offset
                    val buf = ByteArray(Msg.CHUNK_BYTES)
                    do {
                        val n = raf.read(buf).coerceAtLeast(0)
                        frame(Msg.FRAME_CHUNK, MediaChunk(sha, pos, total, buf, n).encode())
                        pos += n
                    } while (isActive && pos < total && n > 0)
                }
                uploads.remove(sha)
            }
        }

        private fun onChunk(c: MediaChunk) {
            val store = media ?: return
            if (inFlight[c.sha] !== this) return
            if (!store.append(c.sha, c.offset, c.data, c.len)) {
                // Out of step (e.g. a stale stream after a reconnect): ask again from what we have.
                send(Msg.WantMedia(c.sha, store.partialSize(c.sha)))
                return
            }
            val got = c.offset + c.len
            _transfers.update { t -> t[c.sha]?.let { t + (c.sha to it.copy(received = got, total = c.total)) } ?: t }
            if (got >= c.total) {
                val ok = store.finish(c.sha, mediaExt(c.sha))
                inFlight.remove(c.sha)
                _transfers.update { it - c.sha }
                if (ok) workspace.touch() else requestMissingMedia()
            }
        }

        private fun onPeer(p: PeerInfo) {
            peer = p
            ready = true
            _peers.update { it + p }
            _status.value = "Connected: " + _peers.value.joinToString { it.name }
            send(Msg.Have(workspace.projectIds().associateWith { workspace.doc(it).versions() }))
            requestMissingMedia()
        }
    }
}
