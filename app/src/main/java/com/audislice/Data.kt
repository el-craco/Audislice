package com.audislice

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Una parte es solo un rango de tiempo: nunca se corta el archivo. */
data class Part(
    val id: String,
    val name: String,
    val start: Long,
    val end: Long,
    val fav: Boolean = false,   // marcada a mano
    val group: Boolean = false  // marcada al marcar todo el compilado
) {
    val isFav: Boolean get() = fav || group
}

/** Un archivo importado. Si tiene partes, funciona como playlist. */
data class Media(
    val id: String,
    val uri: String,
    val name: String,
    val artist: String,
    val video: Boolean,
    val parts: List<Part>,
    val fav: Boolean = false
) {
    /** Elementos reproducibles: un archivo sin dividir cuenta como uno solo. */
    fun entries(): List<Entry> =
        if (parts.isEmpty()) listOf(Entry(this, Part(id, name, 0L, 0L, fav)))
        else parts.map { Entry(this, it) }

    fun title(context: Context, part: Part?): String =
        if (part == null) name else context.getString(R.string.part_n, parts.indexOf(part) + 1)

    /** Desmarcar el compilado no borra las partes marcadas a mano. */
    fun toggleFav(): Media = copy(fav = !fav, parts = parts.map { it.copy(group = !fav) })

    fun toggleFav(itemId: String): Media {
        if (itemId == id) return toggleFav()
        val target = parts.find { it.id == itemId } ?: return this
        val remove = target.isFav
        return copy(
            fav = fav && !remove,
            parts = parts.map { if (it.id == itemId) it.copy(fav = !remove, group = false) else it }
        )
    }
}

data class Entry(val media: Media, val part: Part) {
    val key: String
        get() = media.artist.takeIf { it.isNotBlank() && it != "<unknown>" }?.lowercase() ?: media.id
}

/** itemId puede ser el de una parte o el de un archivo completo. */
fun List<Media>.lookup(itemId: String): Pair<Media, Part?>? {
    val media = find { m -> m.id == itemId || m.parts.any { it.id == itemId } } ?: return null
    return media to media.parts.find { it.id == itemId }
}

object Store {
    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences("audislice", Context.MODE_PRIVATE)

    fun load(context: Context): List<Media> = runCatching {
        val array = JSONArray(prefs(context).getString("library", "[]") ?: "[]")
        List(array.length()) { i ->
            val m = array.getJSONObject(i)
            val p = m.getJSONArray("parts")
            val parts = List(p.length()) { j ->
                val o = p.getJSONObject(j)
                Part(
                    o.getString("id"), o.getString("name"),
                    o.getLong("start"), o.getLong("end"),
                    o.getBoolean("fav"), o.optBoolean("group")
                )
            }
            Media(
                m.getString("id"), m.getString("uri"), m.getString("name"),
                m.getString("artist"), m.getBoolean("video"), parts, m.optBoolean("fav")
            )
        }
    }.getOrDefault(emptyList())

    fun save(context: Context, library: List<Media>) {
        val array = JSONArray()
        library.forEach { m ->
            val parts = JSONArray()
            m.parts.forEach {
                parts.put(
                    JSONObject().put("id", it.id).put("name", it.name)
                        .put("start", it.start).put("end", it.end)
                        .put("fav", it.fav).put("group", it.group)
                )
            }
            array.put(
                JSONObject().put("id", m.id).put("uri", m.uri).put("name", m.name)
                    .put("artist", m.artist).put("video", m.video).put("parts", parts)
                    .put("fav", m.fav)
            )
        }
        prefs(context).edit().putString("library", array.toString()).apply()
    }

    fun mediaItem(context: Context, library: List<Media>, id: String): MediaItem? {
        val (media, part) = library.lookup(id) ?: return null
        val info = MediaMetadata.Builder()
            .setTitle(media.title(context, part))
            .setArtist(media.name)
            .build()
        val builder = MediaItem.Builder().setMediaId(id).setUri(media.uri).setMediaMetadata(info)
        if (part != null) {
            builder.setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(part.start)
                    .setEndPositionMs(part.end)
                    .build()
            )
        }
        return builder.build()
    }
}

fun newPlayer(context: Context): ExoPlayer {
    // Índice de búsqueda en MP3 para que los cortes caigan donde los marcaste.
    val extractors = DefaultExtractorsFactory()
        .setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)
    val audio = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()
    return ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(context, extractors))
        .setAudioAttributes(audio, true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()
}

fun importMedia(context: Context, uri: Uri): Media? = runCatching {
    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    var name = context.getString(R.string.file_default)
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) name = it.getString(0) ?: name
    }
    var artist = ""
    var video = false
    val reader = MediaMetadataRetriever()
    runCatching {
        reader.setDataSource(context, uri)
        artist = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty()
        video = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
    }
    reader.release()
    Media(UUID.randomUUID().toString(), uri.toString(), name, artist, video, emptyList())
}.getOrNull()

/** Respaldo para archivos cuya duración el reproductor no informa. */
fun durationOf(context: Context, uri: String): Long = runCatching {
    val reader = MediaMetadataRetriever()
    try {
        reader.setDataSource(context, Uri.parse(uri))
        reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
    } finally {
        reader.release()
    }
}.getOrDefault(0L)

/** Imagen incrustada o, en videos, el cuadro donde empieza la parte. */
fun loadCover(context: Context, media: Media, atMs: Long, maxPixels: Int): Bitmap? = runCatching {
    val reader = MediaMetadataRetriever()
    try {
        reader.setDataSource(context, Uri.parse(media.uri))
        val art = reader.embeddedPicture
        val full: Bitmap? = if (art != null) BitmapFactory.decodeByteArray(art, 0, art.size)
        else if (media.video) reader.getFrameAtTime(atMs * 1000) else null
        full?.let {
            val scale = maxPixels.toFloat() / maxOf(it.width, it.height)
            if (scale >= 1f) it else Bitmap.createScaledBitmap(
                it,
                (it.width * scale).toInt().coerceAtLeast(1),
                (it.height * scale).toInt().coerceAtLeast(1),
                true
            )
        }
    } finally {
        reader.release()
    }
}.getOrNull()

/** Mezcla evitando repetir archivo/artista seguido, siempre que haya alternativa. */
fun smartShuffle(entries: List<Entry>): List<Entry> {
    val pool = entries.toMutableList()
    val result = ArrayList<Entry>(entries.size)
    while (pool.isNotEmpty()) {
        val last = result.lastOrNull()
        val options = pool.filter { it.key != last?.key && it.media.id != last?.media?.id }
            .ifEmpty { pool.filter { it.media.id != last?.media?.id } }
            .ifEmpty { pool }
        // Si un artista ocupa la mitad o más de lo que queda, hay que usarlo ahora.
        val (key, count) = pool.groupingBy { it.key }.eachCount().maxByOrNull { it.value }!!
        val urgent = if (count * 2 >= pool.size) options.filter { it.key == key } else emptyList()
        val pick = urgent.ifEmpty { options }.random()
        result.add(pick)
        pool.remove(pick)
    }
    return result
}

/** fillGaps = true: las zonas sin seleccionar también se vuelven partes. */
fun splitRanges(selected: List<LongRange>, duration: Long, fillGaps: Boolean): List<LongRange> {
    val sorted = selected.sortedBy { it.first }
    if (!fillGaps) return sorted
    val result = mutableListOf<LongRange>()
    var cursor = 0L
    sorted.forEach {
        if (it.first - cursor >= 500) result.add(cursor..it.first)
        result.add(it)
        cursor = maxOf(cursor, it.last)
    }
    if (duration - cursor >= 500) result.add(cursor..duration)
    return result
}

fun time(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    else "%02d:%02d".format(s / 60, s % 60)
}
