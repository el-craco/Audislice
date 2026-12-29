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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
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
private fun App(c: MediaController?) {
    val context = LocalContext.current
    var library by remember { mutableStateOf(Store.load(context)) }
    var editing by remember { mutableStateOf<Media?>(null) }
    var expanded by remember { mutableStateOf(false) }
    val player = remember { PlayerState() }
    val update: (List<Media>) -> Unit = {
        library = it
        Store.save(context, it)
    }

    LaunchedEffect(c) {
        while (c != null) {
            player.read(c)
            delay(200)
        }
    }

    fun close() {
        if (c != null) closePlayer(context, c, player)
        expanded = false
    }

    val target = editing
    if (target != null) {
        EditorScreen(target, onCancel = { editing = null }) { parts ->
            update(library.map { if (it.id == target.id) it.copy(parts = parts) else it })
            editing = null
        }
    } else {
        // El reproductor completo va encima para no perder el estado de la biblioteca.
        Box(Modifier.fillMaxSize()) {
            Library(c, library, update, onEdit = { c?.pause(); editing = it }) {
                if (c != null && player.id.isNotEmpty()) {
                    CompactPlayer(c, player, library, onExpand = { expanded = true }, onClose = ::close)
                }
            }
            if (expanded && c != null && player.id.isNotEmpty()) {
                FullPlayer(c, player, library, onMinimize = { expanded = false }, onClose = ::close)
            }
        }
    }
}

@Composable
private fun Library(
    c: MediaController?,
    library: List<Media>,
    update: (List<Media>) -> Unit,
    onEdit: (Media) -> Unit,
    bottom: @Composable () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { Store.prefs(context) }
    var boost by remember { mutableFloatStateOf(prefs.getFloat("boost", 0f)) }
    var skip by remember { mutableStateOf(prefs.getBoolean("skip", false)) }
    var smart by remember { mutableStateOf(prefs.getBoolean("smart", true)) }
    var open by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Media?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val added = uris.filter { u -> library.none { it.uri == u.toString() } }
            .mapNotNull { importMedia(context, it) }
        update(library + added)
    }

    fun play(ids: List<String>, mode: String, name: String = "", start: Int = 0, smartMode: Boolean = false) {
        if (c == null || ids.isEmpty()) return
        c.shuffleModeEnabled = false // la mezcla ya viene armada en la lista
        c.setMediaItems(ids.map { MediaItem.Builder().setMediaId(it).build() }, start, 0L)
        c.prepare()
        c.play()
        prefs.edit().putString("mode", "$mode|$smartMode|$name").apply()
    }

    fun playNext(id: String) {
        if (c == null) return
        if (c.mediaItemCount == 0) play(listOf(id), "queue")
        else c.addMediaItem(c.currentMediaItemIndex + 1, MediaItem.Builder().setMediaId(id).build())
        Toast.makeText(context, context.getString(R.string.playing_next), Toast.LENGTH_SHORT).show()
    }

    fun shuffle(entries: List<Entry>, mode: String) {
        val mixed = entries.shuffled()
        val order = if (smart) smartShuffle(mixed) else mixed
        play(order.map { it.part.id }, mode, smartMode = smart)
    }

    fun toggleFav(media: Media, itemId: String = media.id) {
        update(library.map { if (it.id == media.id) it.toggleFav(itemId) else it })
    }

    // Todas las partes de todos los compilados más las canciones sin dividir.
    val all = library.flatMap { it.entries() }
    val favorites = all.filter { it.part.isFav }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Audislice", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Button({ picker.launch(arrayOf("audio/*", "video/*")) }) {
                    IconLabel(Icons.Default.Add, stringResource(R.string.open))
                }
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button({ shuffle(all, "all") }, enabled = c != null && all.isNotEmpty()) {
                    IconLabel(Icons.Default.Shuffle, stringResource(R.string.all))
                }
                OutlinedButton({ shuffle(favorites, "fav") }, enabled = c != null && favorites.isNotEmpty()) {
                    IconLabel(Icons.Filled.Star, stringResource(R.string.play_favorites))
                }
                FilterChip(
                    selected = smart,
                    onClick = { smart = !smart; prefs.edit().putBoolean("smart", smart).apply() },
                    label = { Text(stringResource(R.string.smart)) }
                )
                FilterChip(
                    selected = skip,
                    onClick = { skip = !skip; prefs.edit().putBoolean("skip", skip).apply() },
                    label = { Text(stringResource(R.string.skip_silence)) }
                )
            }
            Text(
                stringResource(R.string.boost, boost.roundToInt()),
                style = MaterialTheme.typography.bodyMedium
            )
            Slider(
                value = boost,
                onValueChange = { boost = it; prefs.edit().putFloat("boost", it).apply() },
                valueRange = 0f..15f
            )
        }

        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)
        ) {
            if (library.isEmpty()) item {
                Text(stringResource(R.string.empty_library), Modifier.padding(top = 24.dp))
            }
            if (favorites.isNotEmpty()) {
                val ids = favorites.map { it.part.id }
                item {
                    Group(
                        title = stringResource(R.string.favorites),
                        info = pluralStringResource(R.plurals.item_count, ids.size, ids.size),
                        onClick = { open = if (open == "fav") null else "fav" }
                    ) {
                        Action(Icons.Default.PlayArrow, stringResource(R.string.order)) { play(ids, "fav_order") }
                        Action(Icons.Default.Shuffle, stringResource(R.string.shuffle)) { shuffle(favorites, "fav") }
                    }
                }
                if (open == "fav") itemsIndexed(favorites) { i, e ->
                    val single = e.media.parts.isEmpty()
                    ItemRow(
                        title = e.media.title(context, if (single) null else e.part),
                        info = if (single) stringResource(R.string.not_split) else e.media.name,
                        fav = true,
                        onPlay = { play(ids, "fav_order", start = i) },
                        onFav = { toggleFav(e.media, e.part.id) },
                        onNext = { playNext(e.part.id) }
                    )
                }
            }
            library.forEach { m ->
                val ids = m.entries().map { it.part.id }
                val single = m.parts.isEmpty()
                item {
                    Group(
                        title = m.name,
                        info = if (single) stringResource(R.string.not_split)
                        else pluralStringResource(R.plurals.part_count, m.parts.size, m.parts.size),
                        onClick = {
                            if (single) {
                                play(ids, "order", m.name)
                            } else {
                                open = if (open == m.id) null else m.id
                            }
                            Unit
                        },
                        star = { FavoriteButton(m.fav) { toggleFav(m) } }
                    ) {
                        Action(Icons.Default.PlayArrow, stringResource(R.string.order)) {
                            play(ids, "order", m.name)
                        }
                        Action(Icons.Default.Shuffle, stringResource(R.string.shuffle)) {
                            play(ids.shuffled(), "shuffle", m.name)
                        }
                        Action(Icons.Default.ContentCut, stringResource(R.string.split)) { onEdit(m) }
                        IconButton({ deleting = m }) {
                            Icon(Icons.Default.Delete, stringResource(R.string.remove))
                        }
                    }
                }
                if (open == m.id) itemsIndexed(m.parts) { i, p ->
                    ItemRow(
                        title = m.title(context, p),
                        info = "${time(p.start)} – ${time(p.end)}",
                        fav = p.isFav,
                        onPlay = { play(ids, "order", m.name, i) },
                        onFav = { toggleFav(m, p.id) },
                        onNext = { playNext(p.id) }
                    )
                }
            }
        }

        bottom()
    }

    deleting?.let { m ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.remove_title)) },
            text = { Text(stringResource(R.string.remove_text)) },
            confirmButton = {
                TextButton({ update(library - m); deleting = null }) { Text(stringResource(R.string.remove)) }
            },
            dismissButton = {
                TextButton({ deleting = null }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
}

@Composable
private fun IconLabel(icon: ImageVector, text: String) {
    Icon(icon, null, Modifier.size(18.dp))
    Spacer(Modifier.width(6.dp))
    Text(text)
}

@Composable
private fun Action(icon: ImageVector, text: String, onClick: () -> Unit) {
    TextButton(onClick, contentPadding = PaddingValues(horizontal = 8.dp)) { IconLabel(icon, text) }
}

@Composable
private fun FavoriteButton(fav: Boolean, onClick: () -> Unit) {
    IconButton(onClick) {
        // Icons.Outlined.Star se ve rellena; el contorno es StarOutline.
        Icon(
            if (fav) Icons.Filled.Star else Icons.Outlined.StarOutline,
            stringResource(R.string.favorite),
            tint = if (fav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
        )
    }
}

@Composable
private fun Group(
    title: String,
    info: String,
    onClick: () -> Unit,
    star: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit
) {
    Card(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 12.dp, top = 8.dp, end = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        info,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                star()
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                content = actions
            )
        }
    }
}

@Composable
private fun ItemRow(
    title: String,
    info: String,
    fav: Boolean,
    onPlay: () -> Unit,
    onFav: () -> Unit,
    onNext: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(info, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        FavoriteButton(fav, onFav)
        IconButton(onNext) {
            Icon(
                Icons.AutoMirrored.Filled.PlaylistPlay,
                stringResource(R.string.play_next),
                tint = MaterialTheme.colorScheme.secondary
            )
        }
    }
}
