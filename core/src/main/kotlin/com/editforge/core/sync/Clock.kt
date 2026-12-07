package com.editforge.core.sync

import kotlinx.serialization.Serializable

/**
 * Hybrid logical clock stamp. Every field change carries one; the highest stamp wins.
 * Ordering is (time, counter, device), so two devices can never produce equal stamps and
 * every replica picks the same winner without talking to the others.
 */
@Serializable
data class Stamp(val time: Long, val counter: Int, val device: String) : Comparable<Stamp> {
    override fun compareTo(other: Stamp): Int =
        compareValuesBy(this, other, Stamp::time, Stamp::counter, Stamp::device)
}

/** Issues stamps for one device. Never goes backwards, even if the wall clock does. */
class Clock(private val device: String, private val wallMs: () -> Long = System::currentTimeMillis) {
    private var lastTime = 0L
    private var lastCounter = 0

    @Synchronized
    fun next(): Stamp {
        val now = wallMs()
        if (now > lastTime) {
            lastTime = now
            lastCounter = 0
        } else {
            lastCounter++
        }
        return Stamp(lastTime, lastCounter, device)
    }

    /** Call for every remote stamp, so a local edit made after seeing it is ordered after it. */
    @Synchronized
    fun observe(stamp: Stamp) {
        if (stamp.time > lastTime || (stamp.time == lastTime && stamp.counter > lastCounter)) {
            lastTime = stamp.time
            lastCounter = stamp.counter
        }
    }
}
