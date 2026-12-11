package com.aramith.shadowamp

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Track(
    val uri: String,
    val fileName: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val size: Long,
    val folderUri: String
) {
    val display: String get() = if (artist.isNotBlank()) "$artist - $title" else title

    /** The file's full folder path, e.g. "Music/Artist/Album" or "/Backup/Itunes/Artist/Album". */
    val directory: String
        get() {
            val u = Uri.parse(uri)
            val full = if (u.scheme == "content") (u.lastPathSegment ?: "").substringAfter(':') else (u.path ?: "")
            return full.substringBeforeLast('/', "")
        }

    /** Sorts by folder, then file name (so albums stay together, in track order). */
    val folderSortKey: String get() = directory.lowercase() + "\u0000" + fileName.lowercase()
}

data class MusicFolder(
    val uri: String,
    val name: String,
    val path: String,
    val enabled: Boolean,
    val count: Int
)

class FoundFile(val uri: String, val name: String, val size: Long)

/** Finds music in the folders the person picked, and keeps a cache of what it found. */
object Library {
    private val AUDIO_EXT = setOf("mp3", "flac", "ogg", "oga", "opus", "m4a", "aac", "wav", "mka", "amr")

    fun isAudio(name: String) = name.substringAfterLast('.', "").lowercase() in AUDIO_EXT

    /** A short name and a readable path for a picked folder, e.g. "Music" and "Internal storage › Music". */
    fun describe(tree: Uri): Pair<String, String> {
        if (tree.scheme == "qnap") {
            val parts = (tree.path ?: "").split('/').filter { it.isNotEmpty() }
            return (parts.lastOrNull() ?: "NAS") to (listOf("NAS") + parts).joinToString(" › ")
        }
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrDefault("")
        val volume = id.substringBefore(':', "")
        val path = id.substringAfter(':', "")
        val volName = when {
            volume == "primary" -> "Internal storage"
            volume.isEmpty() -> "Storage"
            volume.matches(Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}")) -> "SD card"
            else -> volume.replaceFirstChar { it.uppercase() }
        }
        val parts = path.split('/').filter { it.isNotEmpty() }
        val name = parts.lastOrNull() ?: volName
        return name to (listOf(volName) + parts).joinToString(" › ")
    }

    fun listAudio(ctx: Context, tree: Uri, recursive: Boolean): List<FoundFile> {
        val out = ArrayList<FoundFile>()
        val cr = ctx.contentResolver
        val stack = ArrayDeque<String>()
        stack.add(DocumentsContract.getTreeDocumentId(tree))
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        while (stack.isNotEmpty()) {
            val docId = stack.removeLast()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            try {
                cr.query(children, cols, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        val mime = c.getString(2) ?: ""
                        val size = if (c.isNull(3)) 0L else c.getLong(3)
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (recursive && !name.startsWith(".")) stack.add(id)
                        } else if (isAudio(name) || (mime.startsWith("audio/") && !name.startsWith("."))) {
                            out.add(FoundFile(DocumentsContract.buildDocumentUriUsingTree(tree, id).toString(), name, size))
                        }
                    }
                }
            } catch (e: Exception) {
                // A folder we can no longer read: skip it.
            }
        }
        return out
    }

    /** Reads title, artist and length from the file's tags, falling back to its file name. */
    fun readTrack(ctx: Context, f: FoundFile, folderUri: String): Track {
        var title: String? = null
        var artist: String? = null
        var dur = 0L
        val r = MediaMetadataRetriever()
        try {
            // NAS files are named from the file name, so scanning doesn't download every song.
            if (f.uri.startsWith("qnap:")) throw IllegalStateException("remote")
            r.setDataSource(ctx, Uri.parse(f.uri))
            title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
        } finally {
            runCatching { r.release() }
        }
        // NAS music in iTunes-style folders (Artist/Album/01 Song.m4a): take the artist from the folders.
        if (f.uri.startsWith("qnap:") && artist.isNullOrBlank()) {
            val segs = Uri.parse(f.uri).pathSegments
            val rootDepth = Uri.parse(folderUri).pathSegments.size
            if (segs.size - rootDepth >= 3) artist = segs[segs.size - 3]
        }
        if (title.isNullOrBlank()) {
            var base = f.name.substringBeforeLast('.')
            base = base.replace(Regex("^\\d{1,3}\\s*[-._)]\\s*"), "")
            val split = base.split(" - ", limit = 2)
            if (split.size == 2 && (artist.isNullOrBlank() || f.uri.startsWith("qnap:"))) {
                artist = split[0].trim(); title = split[1].trim()
            } else {
                title = base.trim()
            }
        }
        return Track(f.uri, f.name, title ?: f.name, artist?.trim() ?: "", dur, f.size, folderUri)
    }

    /** A song's length as m:ss, or --:-- when it isn't known yet. */
    fun lengthText(ms: Long) = if (ms > 0) formatTime(ms) else "--:--"

    /**
     * Reads a NAS song's real title, artist and length from just the start of the file.
     * Returns the track with a length of -1 if it couldn't be read (so it isn't tried again).
     */
    fun readNasDetails(ctx: Context, t: Track): Track? {
        val path = Uri.parse(t.uri).path ?: return t.copy(durationMs = -1)
        val head = try {
            com.aramith.shadowamp.nas.Nas.fetchHead(ctx, path)
        } catch (e: java.io.IOException) {
            return null // NAS out of reach: leave the song to try again later
        } catch (e: Exception) {
            null
        } ?: return t.copy(durationMs = -1)
        // ShadowAmp's own reader first: it copes with a file that stops after the details.
        TagParser.parse(head, t.size)?.let { info ->
            if (info.durationMs > 0 || info.title != null) {
                return t.copy(
                    title = info.title?.takeIf { it.isNotBlank() } ?: t.title,
                    artist = info.artist?.takeIf { it.isNotBlank() } ?: t.artist,
                    durationMs = if (info.durationMs > 0) info.durationMs else -1
                )
            }
        }
        val ext = t.fileName.substringAfterLast('.', "bin").lowercase()
        val tmp = File.createTempFile("probe", ".$ext", ctx.cacheDir)
        var title: String? = null
        var artist: String? = null
        var dur = 0L
        var bitrate = 0L
        val r = MediaMetadataRetriever()
        try {
            tmp.writeBytes(head)
            r.setDataSource(tmp.path)
            title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            bitrate = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
        } finally {
            runCatching { r.release() }
            tmp.delete()
        }
        // A constant-bitrate MP3 only reports the length of the part we read: work it out from the file size.
        if (ext == "mp3" && bitrate > 0 && t.size > 0) dur = maxOf(dur, t.size * 8000 / bitrate)
        return t.copy(
            title = title?.takeIf { it.isNotBlank() }?.trim() ?: t.title,
            artist = artist?.takeIf { it.isNotBlank() }?.trim() ?: t.artist,
            durationMs = if (dur > 0) dur else -1
        )
    }

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "library.json")

    fun loadTracks(ctx: Context): List<Track> = try {
        val arr = JSONArray(cacheFile(ctx).readText())
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Track(
                o.getString("u"), o.optString("n"), o.optString("t"), o.optString("a"),
                o.optLong("d"), o.optLong("s"), o.optString("f")
            )
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun saveTracks(ctx: Context, tracks: List<Track>) {
        val arr = JSONArray()
        for (t in tracks) {
            arr.put(
                JSONObject().put("u", t.uri).put("n", t.fileName).put("t", t.title).put("a", t.artist)
                    .put("d", t.durationMs).put("s", t.size).put("f", t.folderUri)
            )
        }
        runCatching { cacheFile(ctx).writeText(arr.toString()) }
    }

    fun foldersToJson(list: List<MusicFolder>): String {
        val arr = JSONArray()
        for (f in list) {
            arr.put(JSONObject().put("u", f.uri).put("n", f.name).put("p", f.path).put("e", f.enabled).put("c", f.count))
        }
        return arr.toString()
    }

    fun foldersFromJson(s: String?): List<MusicFolder> = try {
        val arr = JSONArray(s ?: "[]")
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            MusicFolder(o.getString("u"), o.optString("n"), o.optString("p"), o.optBoolean("e", true), o.optInt("c"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun formatTime(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
    }
}
