@file:OptIn(ExperimentalMaterial3Api::class)

package com.audislice

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Copia del estado del reproductor que la interfaz puede observar. */
class PlayerState {
    var id by mutableStateOf("")
    var title by mutableStateOf("")
    var pos by mutableLongStateOf(0L)
    var dur by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
    var repeat by mutableStateOf(false)
    var speed by mutableFloatStateOf(1f)

    fun read(p: Player) {
        id = p.currentMediaItem?.mediaId.orEmpty()
        title = p.mediaMetadata.title?.toString().orEmpty()
        pos = p.currentPosition
        dur = p.duration.coerceAtLeast(0)
        playing = p.playWhenReady && p.playbackState != Player.STATE_ENDED
        repeat = p.repeatMode == Player.REPEAT_MODE_ALL
        speed = p.playbackParameters.speed
    }
}

/** Detiene, vacía la cola y oculta el reproductor. */
fun closePlayer(context: Context, c: MediaController, state: PlayerState) {
    c.stop()
    c.clearMediaItems()
    Store.prefs(context).edit().remove("mode").apply()
    state.read(c)
}

private fun Player.togglePlay(playing: Boolean) {
    if (playing) {
        pause()
    } else {
        if (playbackState == Player.STATE_ENDED) seekTo(0, 0L)
        prepare()
        play()
    }
}

@Composable
private fun Control(
    icon: ImageVector,
    description: Int,
    tint: Color = LocalContentColor.current,
    onClick: () -> Unit
) {
    IconButton(onClick, Modifier.size(40.dp)) {
        Icon(icon, stringResource(description), tint = tint)
    }
}

@Composable
private fun Cover(media: Media?, part: Part?, pixels: Int, modifier: Modifier) {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, media?.uri, part?.start) {
        value = null
        value = media?.let {
            withContext(Dispatchers.IO) {
                loadCover(context, it, part?.start ?: 0L, pixels)?.asImageBitmap()
            }
        }
    }
    Box(
        modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        val bitmap = image
        if (bitmap != null) {
            Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(
                Icons.Default.MusicNote, null, Modifier.fillMaxSize(0.5f),
                tint = MaterialTheme.colorScheme.secondary
            )
        }
    }
}

@Composable
fun CompactPlayer(
    c: MediaController,
    state: PlayerState,
    library: List<Media>,
    onExpand: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val found = library.lookup(state.id)
    val media = found?.first
    val part = found?.second

    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onExpand)
                .padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Cover(media, part, 160, Modifier.size(44.dp))
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(
                    media?.title(context, part) ?: state.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (media != null && part != null) Text(
                    media.name,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Control(Icons.Default.SkipPrevious, R.string.previous) { c.seekToPrevious(); state.read(c) }
            Control(
                if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                if (state.playing) R.string.pause else R.string.play,
                tint = MaterialTheme.colorScheme.primary
            ) { c.togglePlay(state.playing); state.read(c) }
            Control(Icons.Default.SkipNext, R.string.next) { c.seekToNext(); state.read(c) }
            Control(Icons.Default.Close, R.string.stop_close) { onClose() }
        }
    }
}

@Composable
fun FullPlayer(
    c: MediaController,
    state: PlayerState,
    library: List<Media>,
    onMinimize: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val found = library.lookup(state.id)
    val media = found?.first
    val part = found?.second
    val fileDuration = remember(media?.uri) { media?.let { durationOf(context, it.uri) } ?: 0L }
    val duration = when {
        state.dur > 0 -> state.dur
        part != null -> part.end - part.start
        else -> fileDuration
    }
    val max = duration.coerceAtLeast(1).toFloat()
    var drag by remember(state.id) { mutableStateOf<Float?>(null) }
    var speedMenu by remember { mutableStateOf(false) }
    var queue by remember { mutableStateOf<List<Pair<Int, String>>?>(null) }
    val position = drag?.toLong() ?: state.pos

    fun seek(ms: Long) {
        c.seekTo(ms.coerceIn(0, duration))
        state.read(c)
    }
    BackHandler(onBack = onMinimize)

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Control(Icons.Default.KeyboardArrowDown, R.string.minimize) { onMinimize() }
                Control(Icons.Default.Close, R.string.stop_close) { onClose() }
            }

            if (media?.video == true) {
                AndroidView(
                    factory = { PlayerView(it).apply { useController = false } },
                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                    onRelease = { it.player = null },
                    update = { it.player = c }
                )
            } else {
                Cover(media, part, 720, Modifier.fillMaxWidth(0.75f).aspectRatio(1f))
            }

            Text(
                media?.title(context, part) ?: state.title,
                Modifier.padding(top = 16.dp),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            if (media != null && part != null) Text(
                media.name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.secondary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                modeLabel(context, Store.prefs(context).getString("mode", "") ?: ""),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Slider(
                value = position.toFloat().coerceIn(0f, max),
                onValueChange = { drag = it },
                onValueChangeFinished = {
                    drag?.let { seek(it.toLong()) }
                    drag = null
                },
                enabled = duration > 0,
                valueRange = 0f..max
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(time(position), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.weight(1f))
                TextButton({ seek(state.pos - 1000) }, enabled = duration > 0) { Text("−1 s") }
                TextButton({ seek(state.pos + 1000) }, enabled = duration > 0) { Text("+1 s") }
                Spacer(Modifier.weight(1f))
                Text(time(duration), style = MaterialTheme.typography.bodySmall)
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Control(Icons.Default.SkipPrevious, R.string.previous) { c.seekToPrevious(); state.read(c) }
                FilledIconButton({ c.togglePlay(state.playing); state.read(c) }, Modifier.size(64.dp)) {
                    Icon(
                        if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        stringResource(if (state.playing) R.string.pause else R.string.play),
                        Modifier.size(32.dp)
                    )
                }
                Control(Icons.Default.SkipNext, R.string.next) { c.seekToNext(); state.read(c) }
            }

            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Control(
                    Icons.Default.Repeat,
                    R.string.repeat,
                    tint = if (state.repeat) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outline
                ) {
                    c.repeatMode = if (state.repeat) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ALL
                    state.read(c)
                }
                Box {
                    TextButton({ speedMenu = true }) {
                        Icon(Icons.Default.Speed, stringResource(R.string.speed), Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(speedLabel(state.speed))
                    }
                    DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
                        listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { speed ->
                            DropdownMenuItem(
                                text = { Text(speedLabel(speed)) },
                                onClick = {
                                    c.setPlaybackSpeed(speed)
                                    state.read(c)
                                    speedMenu = false
                                }
                            )
                        }
                    }
                }
                Control(Icons.AutoMirrored.Filled.QueueMusic, R.string.queue) {
                    queue = (c.currentMediaItemIndex until c.mediaItemCount).map { i ->
                        val item = c.getMediaItemAt(i)
                        val hit = library.lookup(item.mediaId)
                        val label = if (hit == null) "${item.mediaMetadata.title}"
                        else if (hit.second == null) hit.first.name
                        else "${hit.first.title(context, hit.second)} · ${hit.first.name}"
                        i to label
                    }
                }
            }
        }
    }

    queue?.let { list ->
        AlertDialog(
            onDismissRequest = { queue = null },
            title = { Text(stringResource(R.string.queue_title)) },
            text = {
                LazyColumn {
                    itemsIndexed(list) { n, (index, label) ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { c.seekTo(index, 0L); c.play(); queue = null }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (n == 0) Icon(
                                Icons.Default.PlayArrow, null, Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ queue = null }) { Text(stringResource(R.string.close)) } }
        )
    }
}

private fun speedLabel(speed: Float): String = speed.toString().removeSuffix(".0") + "x"

/** El modo se guarda como "tipo|inteligente|nombre" para poder traducirlo. */
private fun modeLabel(context: Context, raw: String): String {
    val values = raw.split('|', limit = 3)
    if (values.size < 3) return ""
    val (mode, smart, name) = values
    val label = when (mode) {
        "all" -> context.getString(R.string.mode_all)
        "fav" -> context.getString(R.string.mode_fav)
        "fav_order" -> context.getString(R.string.mode_fav_order)
        "order" -> context.getString(R.string.mode_order, name)
        "shuffle" -> context.getString(R.string.mode_shuffle, name)
        "queue" -> context.getString(R.string.queue)
        else -> return ""
    }
    return if (smart == "true") context.getString(R.string.mode_smart, label) else label
}
