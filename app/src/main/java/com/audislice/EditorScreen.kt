@file:OptIn(ExperimentalMaterial3Api::class)

package com.audislice

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import java.util.UUID

@Composable
fun EditorScreen(media: Media, onCancel: () -> Unit, onSave: (List<Part>) -> Unit) {
    val context = LocalContext.current
    val preview = remember {
        newPlayer(context).apply {
            setMediaItem(MediaItem.fromUri(media.uri))
            prepare()
        }
    }
    DisposableEffect(preview) { onDispose { preview.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { preview.pause() }
    BackHandler(onBack = onCancel)

    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf<ClosedFloatingPointRange<Float>?>(null) }
    val selections = remember {
        mutableStateListOf<LongRange>().apply { addAll(media.parts.map { it.start..it.end }) }
    }

    LaunchedEffect(preview) {
        while (true) {
            pos = preview.currentPosition
            dur = preview.duration.coerceAtLeast(0)
            playing = preview.isPlaying
            delay(100)
        }
    }
    val max = dur.coerceAtLeast(1).toFloat()

    fun seek(ms: Long) {
        val target = ms.coerceIn(0, dur)
        preview.seekTo(target)
        pos = target
    }

    fun save(fillGaps: Boolean) {
        val parts = splitRanges(selections, dur, fillGaps).mapIndexed { i, r ->
            val old = media.parts.find { it.start == r.first && it.end == r.last }
            Part(
                old?.id ?: UUID.randomUUID().toString(),
                "Parte ${i + 1}", r.first, r.last, old?.fav ?: false
            )
        }
        onSave(parts)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onCancel) { Text("← Volver") }
            Text(media.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        // Arriba el video; si es audio, no se muestra nada.
        if (media.video) AndroidView(
            factory = { PlayerView(it).apply { useController = false; player = preview } },
            modifier = Modifier.fillMaxWidth().height(200.dp),
            onRelease = { it.player = null }
        )

        Text(
            "${time(pos)} / ${time(dur)}",
            Modifier.align(Alignment.CenterHorizontally),
            style = MaterialTheme.typography.headlineSmall
        )

        val first = MaterialTheme.colorScheme.primary
        val second = MaterialTheme.colorScheme.secondary
        val empty = MaterialTheme.colorScheme.surfaceVariant
        Canvas(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(16.dp)) {
            drawRect(empty)
            selections.sortedBy { it.first }.forEachIndexed { i, r ->
                drawRect(
                    color = if (i % 2 == 0) first else second,
                    topLeft = Offset(size.width * r.first / max, 0f),
                    size = Size(size.width * (r.last - r.first) / max, size.height)
                )
            }
            draft?.let {
                drawRect(
                    color = Color.White.copy(alpha = 0.4f),
                    topLeft = Offset(size.width * it.start / max, 0f),
                    size = Size(size.width * (it.endInclusive - it.start) / max, size.height)
                )
            }
        }
        Slider(
            value = pos.toFloat().coerceIn(0f, max),
            onValueChange = { seek(it.toLong()) },
            valueRange = 0f..max
        )

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton({ seek(pos - 5000) }) { Text("−5s") }
            TextButton({ seek(pos - 1000) }) { Text("−1s") }
            Button({
                if (playing) {
                    preview.pause()
                } else {
                    if (preview.playbackState == Player.STATE_ENDED) preview.seekTo(0L)
                    preview.play()
                }
            }) { Text(if (playing) "⏸" else "▶") }
            TextButton({ seek(pos + 1000) }) { Text("+1s") }
            TextButton({ seek(pos + 5000) }) { Text("+5s") }
        }

        val d = draft
        if (d == null) {
            Button(
                { draft = pos.toFloat()..(pos + 10_000f).coerceAtMost(max) },
                Modifier.fillMaxWidth(),
                enabled = dur > 0
            ) { Text("+ Agregar división") }
        } else {
            Text("Desde ${time(d.start.toLong())} hasta ${time(d.endInclusive.toLong())}")
            RangeSlider(
                value = d,
                onValueChange = {
                    seek((if (it.start != d.start) it.start else it.endInclusive).toLong())
                    draft = it
                },
                valueRange = 0f..max
            )
            Row {
                TextButton({ draft = pos.toFloat()..maxOf(pos.toFloat(), d.endInclusive) }) {
                    Text("Desde = actual")
                }
                TextButton({ draft = minOf(pos.toFloat(), d.start)..pos.toFloat() }) {
                    Text("Hasta = actual")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ draft = null }) { Text("Cancelar") }
                Button(
                    {
                        val range = d.start.toLong()..d.endInclusive.toLong()
                        if (range !in selections) selections.add(range)
                        draft = null
                    },
                    enabled = d.endInclusive - d.start >= 500f
                ) { Text("Agregar selección") }
            }
        }

        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(selections.sortedBy { it.first }) { i, r ->
                Row(
                    Modifier.fillMaxWidth().clickable { seek(r.first) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Selección ${i + 1}: ${time(r.first)} – ${time(r.last)}", Modifier.weight(1f))
                    TextButton({ selections.remove(r) }) { Text("🗑") }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val ready = dur > 0 && selections.isNotEmpty()
            Button({ save(true) }, Modifier.weight(1f), enabled = ready) { Text("Separar todo") }
            OutlinedButton({ save(false) }, Modifier.weight(1f), enabled = ready) {
                Text("Guardar solo selecciones")
            }
        }
    }
}
