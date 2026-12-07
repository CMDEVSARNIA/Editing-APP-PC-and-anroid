package com.editforge.core

import com.editforge.core.sync.Op
import kotlinx.serialization.json.Json
import java.io.File

/** Where a device keeps its op logs. */
interface OpStore {
    fun loadAll(): Map<String, List<Op>>
    fun append(projectId: String, ops: List<Op>)
}

/** One append-only JSON-lines file per project: `<dir>/<projectId>.ops`. A torn last line is skipped. */
class FileOpStore(private val dir: File) : OpStore {
    private val json = Json { ignoreUnknownKeys = true }

    init { dir.mkdirs() }

    override fun loadAll(): Map<String, List<Op>> =
        dir.listFiles { f -> f.name.endsWith(".ops") }.orEmpty().associate { f ->
            f.name.removeSuffix(".ops") to f.readLines().mapNotNull { line ->
                runCatching { json.decodeFromString(Op.serializer(), line) }.getOrNull()
            }
        }

    @Synchronized
    override fun append(projectId: String, ops: List<Op>) {
        require(projectId.all { it.isLetterOrDigit() }) { "bad project id" }
        File(dir, "$projectId.ops").appendText(ops.joinToString("") { json.encodeToString(Op.serializer(), it) + "\n" })
    }
}
