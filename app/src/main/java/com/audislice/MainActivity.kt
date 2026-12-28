@file:OptIn(ExperimentalMaterial3Api::class)

package com.audislice

import android.Manifest
import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val AppColors = darkColorScheme(
    primary = Color(0xFFFFC857),
    onPrimary = Color(0xFF191C2B),
    secondary = Color(0xFF5ED3C6),
    secondaryContainer = Color(0xFF5ED3C6),
    onSecondaryContainer = Color(0xFF191C2B),
    background = Color(0xFF191C2B),
    surface = Color(0xFF191C2B),
    surfaceVariant = Color(0xFF252A40),
    surfaceContainerHighest = Color(0xFF252A40)
)

class MainActivity : ComponentActivity() {
    private var future: ListenableFuture<MediaController>? = null
    private var controller by mutableStateOf<MediaController?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent {
            MaterialTheme(colorScheme = AppColors) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.safeDrawingPadding()) { App(controller) }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val pending = MediaController.Builder(this, token).buildAsync()
        future = pending
        pending.addListener(
            { if (future === pending) controller = runCatching { pending.get() }.getOrNull() },
            ContextCompat.getMainExecutor(this)
        )
    }

    override fun onStop() {
        controller = null
        future?.let { MediaController.releaseFuture(it) }
        future = null
        super.onStop()
    }
}

@Composable
private fun App(controller: MediaController?) {
    val context = LocalContext.current
    var library by remember { mutableStateOf(Store.load(context)) }
    var editing by remember { mutableStateOf<Media?>(null) }
    val update: (List<Media>) -> Unit = {
        library = it
        Store.save(context, it)
    }
    val target = editing
    if (target != null) {
        EditorScreen(target, onCancel = { editing = null }) { parts ->
            update(library.map { if (it.id == target.id) it.copy(parts = parts) else it })
            editing = null
        }
    } else {
        Library(controller, library, update) {
            controller?.pause()
            editing = it
        }
    }
}

@Composable
private fun Library(
    c: MediaController?,
    library: List<Media>,
    update: (List<Media>) -> Unit,
    onEdit: (Media) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { Store.prefs(context) }
    var boost by remember { mutableFloatStateOf(prefs.getFloat("boost", 0f)) }
    var skip by remember { mutableStateOf(prefs.getBoolean("skip", false)) }
    var smart by remember { mutableStateOf(prefs.getBoolean("smart", true)) }
    var mode by remember { mutableStateOf(prefs.getString("mode", "") ?: "") }
    var open by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Media?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val added = uris.filter { u -> library.none { it.uri == u.toString() } }
            .mapNotNull { importMedia(context, it) }
        update(library + added)
    }

    fun play(ids: List<String>, label: String, start: Int = 0) {
        if (c == null || ids.isEmpty()) return
        c.setMediaItems(ids.map { MediaItem.Builder().setMediaId(it).build() }, start, 0L)
        c.prepare()
        c.play()
        mode = label
        prefs.edit().putString("mode", label).apply()
    }

    // Se inserta después de la actual: el orden aleatorio que ya armaste sigue igual.
    fun playNext(id: String) {
        if (c == null) return
        if (c.mediaItemCount == 0) play(listOf(id), "Cola")
        else c.addMediaItem(c.currentMediaItemIndex + 1, MediaItem.Builder().setMediaId(id).build())
        Toast.makeText(context, "Suena a continuación", Toast.LENGTH_SHORT).show()
    }

    fun shuffle(entries: List<Entry>, label: String) {
        val order = if (smart) smartShuffle(entries) else entries.shuffled()
        play(order.map { it.part.id }, if (smart) "$label (inteligente)" else label)
    }

    fun toggleFav(id: String) {
        update(library.map { m ->
            m.copy(parts = m.parts.map { if (it.id == id) it.copy(fav = !it.fav) else it })
        })
    }

    val all = library.flatMap { m -> m.parts.map { Entry(m, it) } }
    val favorites = all.filter { it.part.fav }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Audislice", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                Button({ picker.launch(arrayOf("audio/*", "video/*")) }) { Text("+ Abrir") }
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button({ shuffle(all, "Aleatorio: todas") }, enabled = all.isNotEmpty()) { Text("🔀 Todas") }
                FilterChip(
                    selected = smart,
                    onClick = { smart = !smart; prefs.edit().putBoolean("smart", smart).apply() },
                    label = { Text("Inteligente") }
                )
                FilterChip(
                    selected = skip,
                    onClick = { skip = !skip; prefs.edit().putBoolean("skip", skip).apply() },
                    label = { Text("Sin silencios") }
                )
            }
            Text("Volumen extra: +${boost.roundToInt()} dB")
            Slider(
                value = boost,
                onValueChange = { boost = it; prefs.edit().putFloat("boost", it).apply() },
                valueRange = 0f..15f
            )
        }

        LazyColumn(Modifier.weight(1f)) {
            if (library.isEmpty()) item {
                Text("Tocá «+ Abrir» para elegir audios o videos de tu teléfono.", Modifier.padding(24.dp))
            }
            if (favorites.isNotEmpty()) {
                val ids = favorites.map { it.part.id }
                item {
                    Group("⭐ Favoritos", "${ids.size} partes", { open = if (open == "fav") null else "fav" }) {
                        TextButton({ play(ids, "En orden: favoritos") }) { Text("▶ Orden") }
                        TextButton({ shuffle(favorites, "Aleatorio: favoritos") }) { Text("🔀 Azar") }
                    }
                }
                if (open == "fav") itemsIndexed(favorites) { i, e ->
                    PartRow(
                        e.part, e.media.name,
                        onPlay = { play(ids, "En orden: favoritos", i) },
                        onFav = { toggleFav(e.part.id) },
                        onNext = { playNext(e.part.id) }
                    )
                }
            }
            library.forEach { m ->
                val ids = m.parts.map { it.id }.ifEmpty { listOf(m.id) }
                item {
                    val info = if (m.parts.isEmpty()) "Sin dividir" else "${m.parts.size} partes (tocá para verlas)"
                    Group(m.name, info, {
                        if (m.parts.isEmpty()) {
                            play(ids, m.name)
                        } else {
                            open = if (open == m.id) null else m.id
                        }
                        Unit
                    }) {
                        TextButton({ play(ids, "En orden: ${m.name}") }) { Text("▶ Orden") }
                        TextButton({ play(ids.shuffled(), "Aleatorio: ${m.name}") }) { Text("🔀 Azar") }
                        TextButton({ onEdit(m) }) { Text("✂ Separar") }
                        TextButton({ deleting = m }) { Text("🗑") }
                    }
                }
                if (open == m.id) itemsIndexed(m.parts) { i, p ->
                    PartRow(
                        p, "${time(p.start)} – ${time(p.end)}",
                        onPlay = { play(ids, "En orden: ${m.name}", i) },
                        onFav = { toggleFav(p.id) },
                        onNext = { playNext(p.id) }
                    )
                }
            }
        }

        if (c != null) NowPlaying(c, mode, library)
    }

    deleting?.let { m ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("¿Quitar de Audislice?") },
            text = { Text("Se borran sus divisiones. El archivo original queda en tu teléfono.") },
            confirmButton = { TextButton({ update(library - m); deleting = null }) { Text("Quitar") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancelar") } }
        )
    }
}

@Composable
private fun Group(title: String, info: String, onClick: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 12.dp, end = 4.dp, top = 10.dp)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            Text(info, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), content = actions)
        }
    }
}

@Composable
private fun PartRow(part: Part, info: String, onPlay: () -> Unit, onFav: () -> Unit, onNext: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(start = 28.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(part.name)
            Text(info, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onFav) { Text(if (part.fav) "⭐" else "☆") }
        TextButton(onNext) { Text("+ Siguiente") }
    }
}

private data class Now(
    val id: String = "",
    val title: String = "",
    val source: String = "",
    val pos: Long = 0,
    val dur: Long = 0,
    val playing: Boolean = false,
    val repeat: Boolean = false
)

@Composable
private fun NowPlaying(c: MediaController, mode: String, library: List<Media>) {
    var now by remember { mutableStateOf(Now()) }
    var queue by remember { mutableStateOf<List<Pair<Int, String>>?>(null) }

    LaunchedEffect(c) {
        while (true) {
            now = Now(
                id = c.currentMediaItem?.mediaId.orEmpty(),
                title = c.mediaMetadata.title?.toString().orEmpty(),
                source = c.mediaMetadata.artist?.toString().orEmpty(),
                pos = c.currentPosition,
                dur = c.duration.coerceAtLeast(0),
                playing = c.playWhenReady && c.playbackState != Player.STATE_ENDED,
                repeat = c.repeatMode == Player.REPEAT_MODE_ALL
            )
            delay(300)
        }
    }
    if (now.id.isEmpty()) return

    val isVideo = library.any { m -> m.video && (m.id == now.id || m.parts.any { it.id == now.id }) }
    val max = now.dur.coerceAtLeast(1).toFloat()

    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            if (isVideo) AndroidView(
                factory = { PlayerView(it).apply { useController = false } },
                modifier = Modifier.fillMaxWidth().height(170.dp),
                onRelease = { it.player = null },
                update = { it.player = c }
            )
            Text("${now.title} · ${now.source}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${time(now.pos)} / ${time(now.dur)}   $mode",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Slider(
                value = now.pos.toFloat().coerceIn(0f, max),
                onValueChange = { c.seekTo(it.toLong()); now = now.copy(pos = it.toLong()) },
                valueRange = 0f..max
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton({
                    c.repeatMode = if (now.repeat) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ALL
                }) { Text(if (now.repeat) "🔁 Sí" else "🔁 No") }
                TextButton({ c.seekToPrevious() }) { Text("⏮") }
                Button({
                    if (now.playing) {
                        c.pause()
                    } else {
                        if (c.playbackState == Player.STATE_ENDED) c.seekTo(0, 0L)
                        c.prepare()
                        c.play()
                    }
                }) { Text(if (now.playing) "⏸" else "▶") }
                TextButton({ c.seekToNext() }) { Text("⏭") }
                TextButton({
                    queue = (c.currentMediaItemIndex until c.mediaItemCount).map { i ->
                        val info = c.getMediaItemAt(i).mediaMetadata
                        i to "${info.title} · ${info.artist}"
                    }
                }) { Text("Cola") }
            }
        }
    }

    queue?.let { list ->
        AlertDialog(
            onDismissRequest = { queue = null },
            title = { Text("Cola de reproducción") },
            text = {
                LazyColumn {
                    itemsIndexed(list) { n, (index, label) ->
                        Text(
                            if (n == 0) "▶ $label" else label,
                            Modifier.fillMaxWidth()
                                .clickable { c.seekTo(index, 0L); c.play(); queue = null }
                                .padding(vertical = 10.dp)
                        )
                    }
                }
            },
            confirmButton = { TextButton({ queue = null }) { Text("Cerrar") } }
        )
    }
}
