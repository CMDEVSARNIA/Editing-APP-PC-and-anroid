package com.editforge.core.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Live sync protocol over TCP, in frames: [kind: 1 byte][length: 4 bytes][payload].
 * Kind 0 is one JSON [Msg]; kind 1 is a chunk of a media file (see [MediaChunk]), sent raw so video
 * isn't inflated by base64. Frames are written whole, so edits keep flowing during big transfers.
 *
 *   client → hello(code)        server → welcome | reject
 *   both   → have(versions of every project)
 *   both   → ops(...)           everything the other side is missing, then every new edit as it happens
 *   either → want_media(sha, offset)   → chunks from offset to the end, or no_media(sha)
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

    /** Send me media [sha] starting at byte [offset] (what I already have of it). */
    @Serializable @SerialName("want_media")
    data class WantMedia(val sha: String, val offset: Long) : Msg()

    /** I don't have all of [sha] (yet). */
    @Serializable @SerialName("no_media")
    data class NoMedia(val sha: String) : Msg()

    @Serializable @SerialName("ping")
    data object Ping : Msg()

    companion object {
        const val PROTOCOL = 2
        const val FRAME_MSG: Byte = 0
        const val FRAME_CHUNK: Byte = 1
        const val CHUNK_BYTES = 256 * 1024
        const val MAX_FRAME = 4 * 1024 * 1024
        const val DEFAULT_PORT = 47321
        const val BEACON_PORT = 47322
        val json = Json { ignoreUnknownKeys = true; classDiscriminator = "t" }
        fun encode(m: Msg): String = json.encodeToString(serializer(), m)
        fun decode(line: String): Msg = json.decodeFromString(serializer(), line)
    }
}

/** Binary payload of a chunk frame: sha (64 ASCII hex) + offset (8) + total size (8) + data. */
class MediaChunk(val sha: String, val offset: Long, val total: Long, val data: ByteArray, val len: Int) {
    fun encode(): ByteArray {
        val b = java.nio.ByteBuffer.allocate(80 + len)
        b.put(sha.toByteArray(Charsets.US_ASCII)).putLong(offset).putLong(total).put(data, 0, len)
        return b.array()
    }

    companion object {
        fun decode(payload: ByteArray): MediaChunk {
            require(payload.size >= 80) { "short chunk" }
            val b = java.nio.ByteBuffer.wrap(payload)
            val sha = String(payload, 0, 64, Charsets.US_ASCII)
            b.position(64)
            val offset = b.long
            val total = b.long
            return MediaChunk(sha, offset, total, payload.copyOfRange(80, payload.size), payload.size - 80)
        }
    }
}
