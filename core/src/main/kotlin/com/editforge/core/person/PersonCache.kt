package com.editforge.core.person

import com.editforge.core.model.Media
import com.editforge.core.model.MediaKind
import com.editforge.core.model.Project
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.coroutines.coroutineContext

/** Reads a media file's frames in order for person finding: each call gives the next one as RGB, or null at the end. */
interface PersonFrames : AutoCloseable {
    /** Frame [n] (source time n / [PersonMasks.FPS]) as (RGB bytes, width, height). Called with n = 0, 1, 2… */
    fun frame(n: Int): Triple<ByteArray, Int, Int>?
}

/**
 * This device's person masks ([PersonMasks]), one file per media file in [dir], named by its hash.
 * [need] starts finding the person in footage that a clip with a person effect uses; renderers ask
 * [masks] and skip person effects until they're ready. [progress] (0–1 by media id) is for the editor,
 * [version] goes up each time masks finish, so the preview redraws.
 */
class PersonCache(
    private val dir: File,
    private val scope: CoroutineScope,
    /** Opens a media file's frames for finding the person (decoded small; any size, the network stretches them). */
    private val open: (Media) -> PersonFrames?,
) {
    private val _progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val progress: StateFlow<Map<String, Float>> = _progress.asStateFlow()
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()
    private val _failed = MutableStateFlow<Set<String>>(emptySet())
    val failed: StateFlow<Set<String>> = _failed.asStateFlow()

    private val jobs = HashMap<String, Job>()
    private val opened = HashMap<String, PersonMasks>()

    init { dir.mkdirs() }

    private fun key(m: Media) = m.sha256 ?: m.id
    private fun fileFor(m: Media) = File(dir, key(m) + ".mask")

    /** The masks for [media], if found already. */
    @Synchronized
    fun masks(media: Media): PersonMasks? {
        opened[key(media)]?.let { return it }
        val f = fileFor(media).takeIf { it.isFile } ?: return null
        return PersonMasks.open(f)?.also { opened[key(media)] = it }
    }

    /** Media in [project] that a person effect needs and that has no masks yet. */
    fun pending(project: Project): List<Media> {
        val ids = project.tracks.flatMap { it.clips }.filter { PersonFx.active(it.look) }.mapNotNull { it.mediaId }.toSet()
        return project.media.filter { it.id in ids && it.kind != MediaKind.AUDIO && masks(it) == null }
    }

    /** Starts finding the person in whatever [project]'s person effects need (once per file). */
    fun need(project: Project) { for (m in pending(project)) start(m) }

    @Synchronized
    private fun start(m: Media): Job? {
        if (key(m) in _failed.value) return null
        jobs[key(m)]?.takeIf { it.isActive }?.let { return it }
        val job = scope.launch(Dispatchers.Default) {
            _progress.value = _progress.value + (m.id to 0f)
            val ok = runCatching { build(m) }.getOrElse { false }
            _progress.value = _progress.value - m.id
            if (ok) _version.value++ else if (coroutineContext.isActive) _failed.value = _failed.value + key(m)
        }
        jobs[key(m)] = job
        return job
    }

    private suspend fun build(m: Media): Boolean {
        val ctx = coroutineContext
        val frames = open(m) ?: return false
        return frames.use { fr ->
            val count = PersonMasks.countFor(m.durationUs, m.kind == MediaKind.IMAGE)
            PersonMasks.build(fileFor(m), count, { n -> fr.frame(n) }, cancelled = { !ctx.isActive }) { p ->
                _progress.value = _progress.value + (m.id to p.toFloat())
            }
        }
    }

    /** Finds the person in everything [project] needs and waits for it (exports); [progress] gets 0–1. */
    suspend fun await(project: Project, progress: (Float) -> Unit = {}) {
        val todo = pending(project)
        if (todo.isEmpty()) return
        val jobs = todo.mapNotNull { start(it) }
        while (jobs.any { it.isActive }) {
            val p = _progress.value
            progress(todo.map { p[it.id] ?: 1f }.average().toFloat())
            kotlinx.coroutines.delay(200)
        }
    }

    @Synchronized
    fun close() {
        jobs.values.forEach { it.cancel() }
        opened.values.forEach { runCatching { it.close() } }
        opened.clear()
    }
}
