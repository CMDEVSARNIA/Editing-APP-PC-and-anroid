package com.editforge.core

import com.editforge.core.sync.Op
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/** Phone and PC edit the same project at the same time, offline, then exchange ops in any order. */
class ConvergenceTest {
    private fun exchange(a: Workspace, b: Workspace, id: String, rnd: Random) {
        val toB = a.doc(id).opsSince(b.doc(id).versions()).shuffled(rnd)
        val toA = b.doc(id).opsSince(a.doc(id).versions()).shuffled(rnd)
        b.ingest(id, toB, "a"); a.ingest(id, toA, "b")
    }

    @Test fun `concurrent edits converge whatever the delivery order`() {
        repeat(50) { round ->
            val rnd = Random(round)
            var t = 1_000L
            val pc = Workspace("pc", clock = com.editforge.core.sync.Clock("pc") { t })
            val phone = Workspace("phone", clock = com.editforge.core.sync.Clock("phone") { t })
            val id = pc.createProject("Shared")
            phone.ingest(id, pc.doc(id).allOps(), "pc")
            val main = pc.editor(id).snapshot().tracks.first().id
            val clip = pc.editor(id).addClip(main, 0, 10_000_000)
            phone.ingest(id, pc.doc(id).allOps(), "pc")

            // Both edit while disconnected: same clip, overlapping fields.
            repeat(20) {
                t += rnd.nextLong(0, 3)
                val ws = if (rnd.nextBoolean()) pc else phone
                val e = ws.editor(id)
                when (rnd.nextInt(5)) {
                    0 -> e.moveClip(clip, rnd.nextLong(0, 5_000_000))
                    1 -> e.setVolume(clip, rnd.nextDouble())
                    2 -> e.splitClip(clip, rnd.nextLong(1, 10_000_000))
                    3 -> e.addClip(main, rnd.nextLong(0, 20_000_000), 1_000_000, text = "T$it")
                    else -> e.rename("Name $it from ${ws.deviceId}")
                }
            }
            exchange(pc, phone, id, rnd)
            assertEquals(pc.editor(id).snapshot(), phone.editor(id).snapshot())
            assertEquals(pc.doc(id).versions(), phone.doc(id).versions())
        }
    }

    @Test fun `duplicate and out-of-order ops are harmless`() {
        val pc = Workspace("pc")
        val id = pc.createProject("A")
        val ops: List<Op> = pc.doc(id).allOps()
        val copy = Workspace("phone")
        copy.ingest(id, ops.reversed(), null)
        copy.ingest(id, ops, null)
        assertEquals(pc.editor(id).snapshot(), copy.editor(id).snapshot())
        assertEquals(ops.size, copy.doc(id).opCount())
    }

    @Test fun `later edit to the same field wins on both devices`() {
        var t = 0L
        val pc = Workspace("pc", clock = com.editforge.core.sync.Clock("pc") { t })
        val phone = Workspace("phone", clock = com.editforge.core.sync.Clock("phone") { t })
        val id = pc.createProject("A")
        phone.ingest(id, pc.doc(id).allOps(), null)
        t = 10; pc.editor(id).rename("From PC")
        t = 20; phone.editor(id).rename("From phone")
        exchange(pc, phone, id, Random(1))
        assertEquals("From phone", pc.editor(id).snapshot().name)
        assertEquals("From phone", phone.editor(id).snapshot().name)
    }
}
