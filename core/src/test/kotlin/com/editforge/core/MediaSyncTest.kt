package com.editforge.core

import com.editforge.core.media.MediaStore
import com.editforge.core.model.MediaKind
import com.editforge.core.sync.SyncHub
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.random.Random

class MediaSyncTest {
    private val root = createTempDirectory("ef-media").toFile()
    private fun dir(name: String) = File(root, name).apply { mkdirs() }

    private fun waitUntil(ms: Long = 15_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) { check(System.currentTimeMillis() < end) { "timed out" }; Thread.sleep(20) }
    }

    /** A 3.3 MB "video": several chunks, last one partial. */
    private fun sampleFile(): File = File(dir("src"), "Beach.mp4").apply { writeBytes(Random(7).nextBytes(3_300_000)) }

    @Test fun `phone footage reaches the pc and a second phone through it`() {
        val pc = Workspace("pc"); val pcMedia = MediaStore(dir("pc"))
        val a = Workspace("phoneA"); val aMedia = MediaStore(dir("a"))
        val b = Workspace("phoneB"); val bMedia = MediaStore(dir("b"))
        val file = sampleFile()

        SyncHub(pc, "PC", "123456", pcMedia).use { hub ->
            val port = hub.listen(0)
            SyncHub(a, "Phone A", "123456", aMedia).use { ha ->
                SyncHub(b, "Phone B", "123456", bMedia).use { hb ->
                    ha.connect("127.0.0.1", port); hb.connect("127.0.0.1", port)
                    waitUntil { hub.peers.value.size == 2 }

                    // Phone A imports a clip.
                    val id = a.createProject("Trip")
                    val e = a.editor(id)
                    val sha = aMedia.register(file)
                    val m = e.addMedia(file.name, MediaKind.VIDEO, 4_000_000, sha256 = sha, sizeBytes = file.length())
                    e.addClip(e.snapshot().tracks.first().id, 0, 4_000_000, mediaId = m, name = "Beach")

                    waitUntil { pcMedia.has(sha) && bMedia.has(sha) }
                    assertArrayEquals(file.readBytes(), pcMedia.file(sha)!!.readBytes())
                    assertArrayEquals(file.readBytes(), bMedia.file(sha)!!.readBytes())
                    assertTrue(pcMedia.file(sha)!!.name.endsWith(".mp4"))
                    waitUntil { hub.transfers.value.isEmpty() && hb.transfers.value.isEmpty() }
                }
            }
        }
    }

    @Test fun `interrupted download resumes from the partial file`() {
        val file = sampleFile()
        val bytes = file.readBytes()
        val store = MediaStore(dir("resume"))
        val sha = MediaStore.sha256(file.inputStream())
        assertTrue(store.append(sha, 0, bytes.copyOfRange(0, 1_000_000)))
        assertFalse("gap refused", store.append(sha, 2_000_000, bytes.copyOfRange(2_000_000, 2_100_000)))
        assertEquals(1_000_000, store.partialSize(sha))

        // A peer that has the file sends only the rest.
        val pc = Workspace("pc"); val pcMedia = MediaStore(dir("pc2"))
        val phone = Workspace("phone")
        val id = pc.createProject("P")
        pc.editor(id).addMedia(file.name, MediaKind.VIDEO, 1, sha256 = pcMedia.register(file), sizeBytes = file.length())
        SyncHub(pc, "PC", "1", pcMedia).use { hub ->
            val port = hub.listen(0)
            SyncHub(phone, "Phone", "1", store).use { h ->
                h.connect("127.0.0.1", port)
                waitUntil { store.has(sha) }
                assertArrayEquals(bytes, store.file(sha)!!.readBytes())
            }
        }
    }

    @Test fun `corrupt download is thrown away`() {
        val store = MediaStore(dir("bad"))
        val sha = "a".repeat(64)
        store.append(sha, 0, byteArrayOf(1, 2, 3))
        assertFalse(store.finish(sha, "mp4"))
        assertFalse(store.has(sha))
        assertEquals(0, store.partialSize(sha))
    }

    @Test fun `importing a stream dedupes by content`() {
        val store = MediaStore(dir("imp"))
        val data = Random(1).nextBytes(100_000)
        val s1 = store.importStream(data.inputStream(), "mov")
        val s2 = store.importStream(data.inputStream(), "mov")
        assertEquals(s1, s2)
        assertEquals(1, dir("imp").listFiles { f -> f.name.endsWith(".mov") }!!.size)
    }
}
