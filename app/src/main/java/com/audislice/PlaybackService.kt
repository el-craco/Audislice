package com.audislice

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray

class PlaybackService : MediaSessionService() {
    private lateinit var player: ExoPlayer
    private var session: MediaSession? = null
    private var enhancer: LoudnessEnhancer? = null
    private var errors = 0
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            if (player.isPlaying) saveState()
            handler.postDelayed(this, 5000)
        }
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "boost" || key == "skip") applySettings()
    }

    override fun onCreate() {
        super.onCreate()
        player = newPlayer(this)
        val sessionId = (getSystemService(AUDIO_SERVICE) as AudioManager).generateAudioSessionId()
        player.audioSessionId = sessionId
        enhancer = runCatching { LoudnessEnhancer(sessionId) }.getOrNull()
        applySettings()
        player.setPlaybackSpeed(Store.prefs(this).getFloat("speed", 1f))
        restore()

        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = saveState()

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) errors = 0
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                Store.prefs(this@PlaybackService).edit()
                    .putFloat("speed", playbackParameters.speed).apply()
            }

            override fun onPlayerError(error: PlaybackException) {
                // Si un archivo ya no existe, pasa al siguiente.
                if (++errors < 5 && this@PlaybackService.player.hasNextMediaItem()) {
                    this@PlaybackService.player.seekToNextMediaItem()
                    this@PlaybackService.player.prepare()
                }
            }
        })

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                // La interfaz manda solo el id; acá se arma la parte con su recorte.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>
                ): ListenableFuture<MutableList<MediaItem>> {
                    val library = Store.load(this@PlaybackService)
                    val items = mediaItems.mapNotNull { Store.mediaItem(this@PlaybackService, library, it.mediaId) }
                    return Futures.immediateFuture(items.toMutableList())
                }
            })
            .build()

        Store.prefs(this).registerOnSharedPreferenceChangeListener(prefListener)
        handler.postDelayed(ticker, 5000)
    }

    private fun applySettings() {
        val prefs = Store.prefs(this)
        player.skipSilenceEnabled = prefs.getBoolean("skip", false)
        val db = prefs.getFloat("boost", 0f)
        runCatching {
            enhancer?.setTargetGain((db * 100).toInt()) // milibelios
            enhancer?.setEnabled(db > 0f)
        }
    }

    private fun saveState() {
        if (player.mediaItemCount == 0) {
            // Se cerró el reproductor: no restaurar esta cola la próxima vez.
            Store.prefs(this).edit().remove("queue").remove("index").remove("pos").apply()
            return
        }
        val ids = JSONArray()
        for (i in 0 until player.mediaItemCount) ids.put(player.getMediaItemAt(i).mediaId)
        Store.prefs(this).edit()
            .putString("queue", ids.toString())
            .putInt("index", player.currentMediaItemIndex)
            .putLong("pos", player.currentPosition)
            .putBoolean("repeat", player.repeatMode == Player.REPEAT_MODE_ALL)
            .apply()
    }

    private fun restore() {
        val prefs = Store.prefs(this)
        val library = Store.load(this)
        val ids = JSONArray(prefs.getString("queue", "[]") ?: "[]")
        val items = (0 until ids.length()).mapNotNull { Store.mediaItem(this, library, ids.getString(it)) }
        if (items.isEmpty()) return
        val index = prefs.getInt("index", 0).coerceIn(0, items.lastIndex)
        player.setMediaItems(items, index, prefs.getLong("pos", 0L))
        if (prefs.getBoolean("repeat", false)) player.repeatMode = Player.REPEAT_MODE_ALL
        player.prepare()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        saveState()
        handler.removeCallbacks(ticker)
        Store.prefs(this).unregisterOnSharedPreferenceChangeListener(prefListener)
        enhancer?.release()
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }
}
