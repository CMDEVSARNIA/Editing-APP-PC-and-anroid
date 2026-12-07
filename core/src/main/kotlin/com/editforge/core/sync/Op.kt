package com.editforge.core.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * One field change: "set [field] of [entity] to [value]". It is the only kind of edit there is.
 * Creating an entity is a few puts; deleting it is a put of `deleted = true` (so undo is a put too).
 *
 * [origin] + [seq] identify the op: each device numbers its own ops 1, 2, 3… per project, which
 * lets two replicas find out what the other is missing by comparing one number per device.
 */
@Serializable
data class Op(
    val origin: String,
    val seq: Long,
    val stamp: Stamp,
    val entity: String,
    val field: String,
    val value: JsonElement,
)

/** Highest contiguous seq seen per origin device. */
typealias VersionVector = Map<String, Long>
