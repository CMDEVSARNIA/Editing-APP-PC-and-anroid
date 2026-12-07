package com.editforge.core.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface

/** A PC running EditForge, seen on the local network. */
data class FoundHost(val device: String, val name: String, val address: String, val port: Int, val seenAtMs: Long)

/** The PC announces itself on the LAN every 2 s (UDP broadcast) so phones can list it without typing an IP. */
class LanBeacon(private val device: String, private val name: String, private val syncPort: Int) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start() {
        scope.launch {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                val payload = "EDITFORGE|${Msg.PROTOCOL}|$device|${name.replace('|', ' ')}|$syncPort".toByteArray()
                while (isActive) {
                    broadcastAddresses().forEach { addr ->
                        runCatching { socket.send(DatagramPacket(payload, payload.size, addr, Msg.BEACON_PORT)) }
                    }
                    delay(2_000)
                }
            }
        }
    }

    override fun close() = scope.cancel()

    private fun broadcastAddresses(): List<InetAddress> {
        val list = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.interfaceAddresses }
                .mapNotNull { it.broadcast }
        }.getOrDefault(emptyList())
        return list.ifEmpty { listOf(InetAddress.getByName("255.255.255.255")) }
    }
}

/** Listens for [LanBeacon]s. On Android, hold a WifiManager.MulticastLock while this runs. */
class LanScanner : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _hosts = MutableStateFlow<List<FoundHost>>(emptyList())
    val hosts: StateFlow<List<FoundHost>> = _hosts.asStateFlow()

    fun start() {
        scope.launch {
            val socket = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(Msg.BEACON_PORT)) }
            socket.soTimeout = 2_500
            socket.use {
                val buf = ByteArray(512)
                while (isActive) {
                    val packet = DatagramPacket(buf, buf.size)
                    val got = runCatching { socket.receive(packet) }.isSuccess
                    val now = System.currentTimeMillis()
                    val fresh = _hosts.value.filter { now - it.seenAtMs < 8_000 }.toMutableList()
                    if (got) {
                        val parts = String(packet.data, 0, packet.length).split('|')
                        if (parts.size == 5 && parts[0] == "EDITFORGE" && parts[1] == Msg.PROTOCOL.toString()) {
                            fresh.removeAll { it.device == parts[2] }
                            fresh += FoundHost(parts[2], parts[3], packet.address.hostAddress ?: "", parts[4].toIntOrNull() ?: Msg.DEFAULT_PORT, now)
                        }
                    }
                    _hosts.value = fresh.sortedBy { it.name }
                }
            }
        }
    }

    override fun close() = scope.cancel()
}

/** This device's LAN IPv4 addresses, for showing "connect to 192.168.1.20" on the PC. */
fun localIpv4Addresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.isVirtual }
        .flatMap { it.inetAddresses.toList() }
        .filter { it is java.net.Inet4Address && it.isSiteLocalAddress }
        .mapNotNull { it.hostAddress }
}.getOrDefault(emptyList())
