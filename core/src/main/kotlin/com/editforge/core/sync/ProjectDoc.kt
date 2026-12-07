package com.editforge.core.sync

import kotlinx.serialization.json.JsonElement

/**
 * A replicated project: a map of entity → field → (value, stamp), plus the op log it was built from.
 *
 * Merging is last-writer-wins per field, by [Stamp]. Applying the same ops in any order, any number
 * of times, gives the same state on every device, which is what lets a phone and a PC edit the same
 * project at once. Two people changing *different* fields of one clip both keep their change;
 * changing the *same* field keeps the later one.
 */
class ProjectDoc(val projectId: String) {
    private class Cell(val value: JsonElement, val stamp: Stamp)

    private val entities = LinkedHashMap<String, HashMap<String, Cell>>()
    private val log = HashMap<String, MutableList<Op>>()
    private val pending = HashMap<String, java.util.TreeMap<Long, Op>>()

    /** Applies [op] if it is new. Out-of-order ops wait until the gap before them is filled. */
    @Synchronized
    fun apply(op: Op): List<Op> {
        val applied = mutableListOf<Op>()
        var next: Op? = op
        while (next != null) {
            val ops = log.getOrPut(next.origin) { mutableListOf() }
            val expected = ops.size + 1L
            when {
                next.seq < expected -> return applied // already have it
                next.seq > expected -> {
                    pending.getOrPut(next.origin) { java.util.TreeMap() }[next.seq] = next
                    return applied
                }
            }
            ops += next
            merge(next)
            applied += next
            next = pending[next.origin]?.remove(next.seq + 1)
        }
        return applied
    }

    private fun merge(op: Op) {
        val fields = entities.getOrPut(op.entity) { HashMap() }
        val current = fields[op.field]
        if (current == null || op.stamp > current.stamp) fields[op.field] = Cell(op.value, op.stamp)
    }

    @Synchronized
    fun versions(): VersionVector = log.mapValues { it.value.size.toLong() }

    @Synchronized
    fun lastSeq(device: String): Long = log[device]?.size?.toLong() ?: 0L

    /** Every op the holder of [peer] does not have yet, in an order it can apply directly. */
    @Synchronized
    fun opsSince(peer: VersionVector): List<Op> =
        log.flatMap { (origin, ops) -> ops.drop((peer[origin] ?: 0L).toInt().coerceAtMost(ops.size)) }

    @Synchronized
    fun allOps(): List<Op> = opsSince(emptyMap())

    @Synchronized
    fun field(entity: String, field: String): JsonElement? = entities[entity]?.get(field)?.value

    /** Snapshot of every entity of [type] ("clip", "track"…) as id → fields, deleted ones included. */
    @Synchronized
    fun entitiesOf(type: String): Map<String, Map<String, JsonElement>> {
        val prefix = "$type:"
        return entities.filterKeys { it.startsWith(prefix) }
            .map { (key, fields) -> key.removePrefix(prefix) to fields.mapValues { it.value.value } }
            .toMap()
    }

    @Synchronized
    fun opCount(): Int = log.values.sumOf { it.size }
}
