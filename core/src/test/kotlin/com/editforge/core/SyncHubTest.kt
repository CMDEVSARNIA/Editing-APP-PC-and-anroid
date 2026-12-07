package com.editforge.core

import com.editforge.core.sync.SyncHub
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real sockets on localhost: a PC hub and two phones editing live. */
class SyncHubTest {
    private fun waitUntil(ms: Long = 5_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(10)
        }
    }

    @Test fun `edits flow live between pc and two phones`() {
        val pc = Workspace("pc")
        val phoneA = Workspace("phoneA")
        val phoneB = Workspace("phoneB")
        val id = pc.createProject("Live")
        val offline = phoneA.createProject("Made on the bus") // made before connecting

        SyncHub(pc, "PC", "123456").use { hub ->
            val port = hub.listen(0)
            SyncHub(phoneA, "Phone A", "123456").use { a ->
                SyncHub(phoneB, "Phone B", "123456").use { b ->
                    a.connect("127.0.0.1", port)
                    b.connect("127.0.0.1", port)
                    runBlocking { withTimeout(5_000) { hub.peers.first { it.size == 2 } } }

                    waitUntil { phoneB.projectIds().containsAll(setOf(id, offline)) && pc.projectIds().contains(offline) }

                    // Phone A splits a clip the PC added; phone B sees it through the PC.
                    val main = pc.editor(id).snapshot().tracks.first().id
                    val clip = pc.editor(id).addClip(main, 0, 8_000_000, name = "Beach")
                    waitUntil { phoneA.editor(id).snapshot().clip(clip) != null }
                    phoneA.editor(id).splitClip(clip, 3_000_000)
                    waitUntil { phoneB.editor(id).snapshot().tracks.first().clips.size == 2 }

                    waitUntil { pc.editor(id).snapshot() == phoneB.editor(id).snapshot() && pc.editor(id).snapshot() == phoneA.editor(id).snapshot() }
                    assertEquals("Made on the bus", pc.editor(offline).snapshot().name)
                }
            }
        }
    }

    @Test fun `wrong pairing code is refused`() {
        val pc = Workspace("pc")
        pc.createProject("Private")
        val phone = Workspace("phone")
        SyncHub(pc, "PC", "111111").use { hub ->
            val port = hub.listen(0)
            SyncHub(phone, "Phone", "999999").use { c ->
                c.connect("127.0.0.1", port)
                waitUntil { c.status.value.startsWith("Refused") }
                assertTrue(phone.projectIds().isEmpty())
            }
        }
    }
}
