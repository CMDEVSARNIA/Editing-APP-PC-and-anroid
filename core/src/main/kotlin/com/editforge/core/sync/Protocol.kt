package com.editforge.core.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Live sync protocol, one JSON object per line over TCP.
 *
 *   client → hello(code)        server → welcome | reject
 *   both   → have(versions of every project)
 *   both   → ops(...)           everything the other side is missing, then every new edit as it happens
 *
 * Ops are idempotent, so resending is harmless and reconnecting is just "hello" + "have" again.
 */
@Serializable
sealed class Msg {
    @Serializable @SerialName("hello")
    data class Hello(val device: String, val name: String, val code: String, val protocol: Int = PROTOCOL) : Msg()

    @Serializable @SerialName("welcome")
    data class Welcome(val device: String, val name: String) : Msg()

    @Serializable @SerialName("reject")
    data class Reject(val reason: String) : Msg()

    @Serializable @SerialName("have")
    data class Have(val projects: Map<String, VersionVector>) : Msg()

    @Serializable @SerialName("ops")
    data class Ops(val project: String, val ops: List<Op>) : Msg()

    @Serializable @SerialName("ping")
    data object Ping : Msg()

    companion object {
        const val PROTOCOL = 1
        const val DEFAULT_PORT = 47321
        const val BEACON_PORT = 47322
        val json = Json { ignoreUnknownKeys = true; classDiscriminator = "t" }
        fun encode(m: Msg): String = json.encodeToString(serializer(), m)
        fun decode(line: String): Msg = json.decodeFromString(serializer(), line)
    }
}
