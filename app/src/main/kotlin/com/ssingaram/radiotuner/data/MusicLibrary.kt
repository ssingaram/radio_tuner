package com.ssingaram.radiotuner.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.ssingaram.radiotuner.audio.Recorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Audio files on the device, including recordings made by this app. */
class MusicLibrary(private val context: Context) {
    private val state = MutableStateFlow<List<Track>>(emptyList())
    val tracks = state.asStateFlow()

    fun find(mediaId: String): Track? = state.value.firstOrNull { it.mediaId == mediaId }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val m = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val cols = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.RELATIVE_PATH, MediaStore.Audio.Media.DISPLAY_NAME)
        val out = ArrayList<Track>()
        runCatching {
            context.contentResolver.query(m, cols, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE")?.use { c ->
                while (c.moveToNext()) {
                    val rec = c.getString(6).orEmpty().startsWith(Recorder.FOLDER)
                    val file = c.getString(7).orEmpty()
                    fun text(i: Int) = c.getString(i)?.takeIf { it != MediaStore.UNKNOWN_STRING }.orEmpty()
                    out += Track(c.getLong(0), ContentUris.withAppendedId(m, c.getLong(0)),
                        if (rec) file.substringBeforeLast('.') else text(1).ifBlank { file },
                        if (rec) "Recording" else text(2), if (rec) "" else text(3), c.getLong(4),
                        if (rec) null else ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), c.getLong(5)), rec, file)
                }
            }
        }
        // Newest recordings first, then music by title.
        state.value = out.filter { it.isRecording }.sortedByDescending { it.id } + out.filter { !it.isRecording }
    }

    suspend fun delete(t: Track): Boolean = withContext(Dispatchers.IO) {
        val ok = runCatching { context.contentResolver.delete(t.uri, null, null) > 0 }.getOrDefault(false)
        refresh()
        ok
    }
}
