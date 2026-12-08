package com.editforge.android

import android.content.ContentResolver
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Editor
import com.editforge.core.model.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Imported(val mediaId: String, val kind: MediaKind, val durationUs: Long, val name: String)

/**
 * Copies a picked file into EditForge's media folder (so it can be sent to the PC and survives the
 * gallery deleting it), reads its length and size, and adds it to the project's media (not the timeline).
 */
class MediaImporter(private val resolver: ContentResolver, private val media: MediaStore) {
    suspend fun import(editor: Editor, uri: Uri): Imported? {
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Clip"
        val mime = resolver.getType(uri).orEmpty().ifEmpty {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()).orEmpty()
        }
        val isImage = mime.startsWith("image/")
        val ext = name.substringAfterLast('.', "").lowercase().takeIf { it.length in 1..5 }
            ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: when {
                isImage -> "jpg"; mime.startsWith("audio/") -> "m4a"; else -> "mp4"
            }
        val (sha, file) = withContext(Dispatchers.IO) {
            val sha = resolver.openInputStream(uri)?.use { media.importStream(it, ext) } ?: return@withContext null
            sha to media.file(sha)
        } ?: return null
        var w = 0; var h = 0
        val durationUs = withContext(Dispatchers.IO) {
            runCatching {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(file?.absolutePath)
                    if (isImage) {
                        w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_IMAGE_WIDTH)?.toIntOrNull() ?: 0
                        h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_IMAGE_HEIGHT)?.toIntOrNull() ?: 0
                        val rotation = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_IMAGE_ROTATION)?.toIntOrNull() ?: 0
                        if (rotation == 90 || rotation == 270) { val t = w; w = h; h = t }
                        IMAGE_US
                    } else {
                        w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                        h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                        val rotation = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                        if (rotation == 90 || rotation == 270) { val t = w; w = h; h = t }
                        (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 } ?: 5_000L) * 1000
                    }
                } finally {
                    r.release() // not AutoCloseable before Android 10
                }
            }.getOrDefault(if (isImage) IMAGE_US else 5_000_000L)
        }
        if (isImage && (w == 0 || h == 0)) withContext(Dispatchers.IO) {
            // Pictures without metadata (PNG, WebP): read just the size.
            runCatching {
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(file?.absolutePath, o)
                w = o.outWidth.coerceAtLeast(0); h = o.outHeight.coerceAtLeast(0)
            }
        }
        val kind = when {
            isImage -> MediaKind.IMAGE
            mime.startsWith("audio/") -> MediaKind.AUDIO
            else -> MediaKind.VIDEO
        }
        val id = editor.addMedia(name, kind, durationUs, w, h, sha256 = sha, sizeBytes = file?.length() ?: 0L, ext = ext)
        return Imported(id, kind, durationUs, name)
    }

    companion object { const val IMAGE_US = 3_000_000L }
}
