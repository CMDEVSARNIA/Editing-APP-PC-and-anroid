package com.editforge.desktop.media

import com.editforge.core.geometry.Homography
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * A moved, pinned or attached layer. FFmpeg's only per-frame warp (`perspective`) is GPL-only and
 * EditForge bundles an LGPL FFmpeg, so the warp happens here instead: a helper ffmpeg ([args])
 * decodes and styles the layer (key, look, speed, opacity, text) to raw RGBA, Skia warps every
 * frame onto a transparent [outW]×[outH] canvas, and the main ffmpeg reads the result.
 */
class LayerFeed(
    /** ffmpeg arguments that write the unwarped layer, [srcW]×[srcH] RGBA, to stdout. */
    val args: List<String>,
    val srcW: Int,
    val srcH: Int,
    val outW: Int,
    val outH: Int,
    /** Source pixels → canvas pixels for the layer's frame [n] (0 = its first frame in this render). */
    val matrix: (n: Int) -> Homography,
)

/**
 * The running [LayerFeed]s of one render. Each is served on a loopback socket that the main ffmpeg
 * reads as a raw video input; [open] returns its URL. Close it when the main ffmpeg is done.
 */
class LayerFeeds(private val ff: Ffmpeg, private val dir: File) : AutoCloseable {
    private class Running(val server: ServerSocket, val process: Process?, val thread: Thread) {
        @Volatile var socket: Socket? = null
    }

    private val running = mutableListOf<Running>()
    private val errors = ConcurrentLinkedQueue<String>()
    @Volatile private var closing = false

    @Synchronized
    fun open(feed: LayerFeed): String {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val log = File(dir, "feed-${running.size}.log")
        val process = ff.start(feed.args, dir, log)
        lateinit var r: Running
        val thread = Thread({ pump(r, feed, log) }, "layer-feed").apply { isDaemon = true }
        r = Running(server, process, thread)
        running += r
        thread.start()
        return "tcp://127.0.0.1:${server.localPort}"
    }

    /**
     * Frames drawn here ([draw] gives frame n as [w]×[h] RGBA, n = 0 until [frames]), served like a
     * layer for the main ffmpeg to read: the overlay effects (snow, sparkles…).
     */
    @Synchronized
    fun generate(w: Int, h: Int, frames: Int, draw: (Int) -> ByteArray): String {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        lateinit var r: Running
        val thread = Thread({
            try {
                r.server.accept().use { sock ->
                    r.socket = sock
                    val out = BufferedOutputStream(sock.getOutputStream(), 1 shl 20)
                    for (n in 0 until frames) {
                        val px = draw(n)
                        check(px.size == w * h * 4)
                        try { out.write(px) } catch (_: IOException) { return@use } // the main ffmpeg has all it needs
                    }
                    runCatching { out.flush() }
                }
            } catch (e: IOException) {
                if (!closing) errors += "overlay: ${e.message}"
            } catch (e: RuntimeException) {
                errors += "overlay: $e"
            }
        }, "overlay-feed").apply { isDaemon = true }
        r = Running(server, null, thread)
        running += r
        thread.start()
        return "tcp://127.0.0.1:${server.localPort}"
    }

    private fun pump(r: Running, feed: LayerFeed, log: File) {
        try {
            r.server.accept().use { sock ->
                r.socket = sock
                val out = BufferedOutputStream(sock.getOutputStream(), 1 shl 20)
                val input = DataInputStream(BufferedInputStream(r.process!!.inputStream, 1 shl 20))
                val src = ByteArray(feed.srcW * feed.srcH * 4)
                Warper(feed).use { w ->
                    var n = 0
                    while (true) {
                        try { input.readFully(src) } catch (_: EOFException) { break }
                        try { out.write(w.warp(src, n++)) } catch (_: IOException) { return } // the main ffmpeg has all it needs
                    }
                    runCatching { out.flush() }
                }
            }
            // The helper ended on its own: fine if it finished, worth reporting if it failed.
            if (!closing && r.process!!.waitFor() != 0) {
                errors += "layer: " + runCatching { log.readText().trim().lines().takeLast(3).joinToString(" | ") }.getOrDefault("failed")
            }
        } catch (e: IOException) {
            if (!closing) errors += "layer: ${e.message}"
        }
    }

    /** Ends the helpers' sockets (so the pumps finish) and returns the first helper failure, if any. */
    fun error(): String? {
        synchronized(this) { running.toList() }.forEach { r ->
            runCatching { r.server.close() }
            r.thread.join(3000)
        }
        return errors.peek()
    }

    /** Throws if a helper failed. Call after the main ffmpeg finished. */
    fun check() { error()?.let { throw FfmpegException(it) } }

    override fun close() {
        closing = true
        val all = synchronized(this) { running.toList().also { running.clear() } }
        all.forEach { r ->
            runCatching { r.server.close() }
            runCatching { r.socket?.close() }
            r.process?.destroyForcibly()
        }
        all.forEach { it.thread.join(2000) }
    }
}

/** Draws one layer frame through its matrix onto a cleared canvas, with bilinear filtering. */
private class Warper(private val f: LayerFeed) : AutoCloseable {
    private val surface = Surface.makeRaster(ImageInfo(f.outW, f.outH, ColorType.RGBA_8888, ColorAlphaType.PREMUL))
    private val srcInfo = ImageInfo(f.srcW, f.srcH, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
    // FFmpeg's rgba is straight (not premultiplied) alpha, both ways.
    private val outInfo = ImageInfo(f.outW, f.outH, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
    private val bitmap = Bitmap().apply { allocPixels(outInfo) }
    private val srcRect = Rect.makeWH(f.srcW.toFloat(), f.srcH.toFloat())
    private val sampling = FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)

    fun warp(src: ByteArray, n: Int): ByteArray {
        val c = surface.canvas
        c.clear(0)
        val h = f.matrix(n).h.map { it.toFloat() }
        Image.makeRaster(srcInfo, src, f.srcW * 4).use { img ->
            c.save()
            c.setMatrix(Matrix33(h[0], h[1], h[2], h[3], h[4], h[5], h[6], h[7], h[8]))
            c.drawImageRect(img, srcRect, srcRect, sampling, null, true)
            c.restore()
        }
        surface.readPixels(bitmap, 0, 0)
        return bitmap.readPixels(outInfo, f.outW * 4, 0, 0)!!
    }

    override fun close() { bitmap.close(); surface.close() }
}
