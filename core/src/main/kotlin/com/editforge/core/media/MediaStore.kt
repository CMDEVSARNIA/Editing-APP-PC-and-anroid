package com.editforge.core.media

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Properties

/**
 * A device's media files, addressed by SHA-256 of their content. The project only stores the hash,
 * so any device can tell whether it already has a clip's file, and the same file is never sent twice.
 *
 * Files are either *registered* where they already are (a PC's own footage, no copy), or kept in
 * [dir] (files received from another device, or imported from a content URI on Android).
 * Downloads land in `<sha>.part` first, so an interrupted transfer resumes where it stopped.
 */
class MediaStore(private val dir: File) {
    private val indexFile = File(dir, "index.properties")
    private val index = Properties()

    init {
        dir.mkdirs()
        if (indexFile.exists()) indexFile.inputStream().use { index.load(it) }
    }

    /** Hashes [file] and remembers where it is. Returns its sha256. */
    @Synchronized
    fun register(file: File): String {
        val sha = file.inputStream().use { sha256(it) }
        index.setProperty(sha, file.absolutePath)
        save()
        return sha
    }

    /** Copies a stream into the store (hashing on the way). Returns its sha256. */
    fun importStream(input: InputStream, extension: String): String {
        val tmp = File.createTempFile("import", ".tmp", dir)
        val digest = MessageDigest.getInstance("SHA-256")
        tmp.outputStream().use { out ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
                out.write(buf, 0, n)
            }
        }
        val sha = digest.digest().toHex()
        val target = stored(sha, extension)
        if (target.exists()) tmp.delete() else tmp.renameTo(target)
        return sha
    }

    /** The file for [sha], if this device has all of it. */
    @Synchronized
    fun file(sha: String): File? {
        if (!isSha(sha)) return null
        index.getProperty(sha)?.let { File(it) }?.takeIf { it.isFile }?.let { return it }
        return dir.listFiles { f -> f.name.startsWith("$sha.") && !f.name.endsWith(".part") }?.firstOrNull()
    }

    fun has(sha: String) = file(sha) != null

    /** Bytes of [sha] received so far (0 if none). */
    fun partialSize(sha: String): Long = part(sha).takeIf { it.exists() }?.length() ?: 0L

    /** Appends a received chunk if it continues the partial file; returns false if it doesn't fit. */
    @Synchronized
    fun append(sha: String, offset: Long, bytes: ByteArray, len: Int = bytes.size): Boolean {
        if (!isSha(sha)) return false
        val p = part(sha)
        if ((if (p.exists()) p.length() else 0L) != offset) return false
        RandomAccessFile(p, "rw").use { it.seek(offset); it.write(bytes, 0, len) }
        return true
    }

    /** Checks the finished download against its hash and moves it into the store. */
    @Synchronized
    fun finish(sha: String, extension: String): Boolean {
        val p = part(sha)
        val ok = p.exists() && p.inputStream().use { sha256(it) } == sha
        if (!ok) { p.delete(); return false }
        return p.renameTo(stored(sha, extension))
    }

    private fun stored(sha: String, ext: String) = File(dir, "$sha.${ext.filter { it.isLetterOrDigit() }.take(8).ifEmpty { "bin" }}")
    private fun part(sha: String) = File(dir, "$sha.part")
    private fun save() = indexFile.outputStream().use { index.store(it, "EditForge media index: sha256 = path") }

    companion object {
        fun isSha(s: String) = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }

        fun sha256(input: InputStream): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
            return digest.digest().toHex()
        }

        private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    }
}
