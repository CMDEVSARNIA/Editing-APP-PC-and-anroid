package com.editforge.core

import com.editforge.core.model.Canvas
import com.editforge.core.model.Editor
import com.editforge.core.model.ProjectSummary
import com.editforge.core.sync.Clock
import com.editforge.core.sync.Op
import com.editforge.core.sync.ProjectDoc
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Every project on this device. Local edits and edits arriving from other devices both come
 * through here: they are applied, saved to [store], and announced to listeners (the UI through
 * [revision], the sync engine through [addListener]).
 */
class Workspace(
    val deviceId: String,
    private val store: OpStore? = null,
    val clock: Clock = Clock(deviceId),
) {
    /** Ops newly applied to [projectId]; [source] is the connection they came from (null = this device). */
    fun interface Listener {
        fun onOps(projectId: String, ops: List<Op>, source: Any?)
    }

    private val docs = ConcurrentHashMap<String, ProjectDoc>()
    private val editors = ConcurrentHashMap<String, Editor>()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val _revision = MutableStateFlow(0L)

    /** Bumps on every change, local or remote. Collect it to redraw. */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    init {
        store?.loadAll()?.forEach { (projectId, ops) ->
            val doc = doc(projectId)
            ops.forEach { doc.apply(it); clock.observe(it.stamp) }
        }
    }

    fun addListener(l: Listener) { listeners += l }
    fun removeListener(l: Listener) { listeners -= l }

    fun projectIds(): Set<String> = docs.keys.toSet()

    fun doc(projectId: String): ProjectDoc = docs.getOrPut(projectId) { ProjectDoc(projectId) }

    fun editor(projectId: String): Editor = editors.getOrPut(projectId) {
        Editor(doc(projectId), deviceId, clock::next) { ops -> ingest(projectId, ops, source = null) }
    }

    fun projects(): List<ProjectSummary> = docs.keys.mapNotNull { id ->
        val doc = docs.getValue(id)
        val fields = doc.entitiesOf("project")[id] ?: return@mapNotNull null
        if ((fields["deleted"]?.toString()) == "true") return@mapNotNull null
        val p = editor(id).snapshot()
        ProjectSummary(id, p.name, p.canvas, p.tracks.sumOf { it.clips.size }, p.durationUs)
    }.sortedBy { it.name.lowercase() }

    /** New project with a main video track, a text track and an audio track, like a fresh CapCut project. */
    fun createProject(name: String, canvas: Canvas = Canvas.Vertical): String {
        val id = Editor.newId()
        val e = editor(id)
        e.edit("New project") {
            put("project:$id", "name", name.trim().ifEmpty { "Untitled" })
            put("project:$id", "w", canvas.width); put("project:$id", "h", canvas.height); put("project:$id", "fps", canvas.fps)
        }
        e.addTrack(com.editforge.core.model.TrackKind.VIDEO)
        e.addTrack(com.editforge.core.model.TrackKind.TEXT)
        e.addTrack(com.editforge.core.model.TrackKind.AUDIO)
        return id
    }

    fun deleteProject(projectId: String) {
        editor(projectId).edit("Delete project") { put("project:$projectId", "deleted", true) }
    }

    /** Redraw without an edit (e.g. a media file just finished downloading). */
    fun touch() { _revision.value++ }

    /** Applies ops from this device or a peer. Returns the ones that were new. */
    fun ingest(projectId: String, ops: List<Op>, source: Any?): List<Op> {
        if (ops.isEmpty()) return ops
        val doc = doc(projectId)
        val applied = ops.flatMap { op -> clock.observe(op.stamp); doc.apply(op) }
        if (applied.isNotEmpty()) {
            store?.append(projectId, applied)
            _revision.value++
            listeners.forEach { it.onOps(projectId, applied, source) }
        }
        return applied
    }
}
