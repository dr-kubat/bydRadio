package kg.carradio

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * Фоновое воспроизведение. Через MediaSession работают кнопки на руле,
 * Bluetooth-управление и уведомление.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private val handler = Handler(Looper.getMainLooper())
    private var retries = 0

    private val retryRunnable = Runnable {
        if (player.playWhenReady && player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
            player.prepare()
        }
    }

    override fun onCreate() {
        super.onCreate()

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("CarRadio/1.0")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(20_000)

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.repeatMode = Player.REPEAT_MODE_ALL // «следующая» после последней — снова первая

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // Пропал интернет (туннель, нет покрытия): пробуем снова, до бесконечности
                retries++
                handler.removeCallbacks(retryRunnable)
                handler.postDelayed(retryRunnable, 2000L * minOf(retries, 5))
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) retries = 0
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                mediaItem?.mediaId?.let { StationStore.setLastId(this@PlaybackService, it) }
            }
        })

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        session = MediaSession.Builder(this, DashboardPlayer(player))
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                // Контроллер передаёт адрес потока в requestMetadata — восстанавливаем URI
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>
                ): ListenableFuture<MutableList<MediaItem>> {
                    val items = mediaItems.map { item ->
                        val uri: Uri? = item.requestMetadata.mediaUri ?: item.localConfiguration?.uri
                        if (uri != null) item.buildUpon().setUri(uri).build() else item
                    }.toMutableList()
                    return Futures.immediateFuture(items)
                }
            })
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}

/**
 * Обёртка над плеером для приборной панели, шторки и магнитолы:
 * разбирает «Исполнитель - Песня» из потока на отдельные поля
 * и всегда держит название станции и логотип в метаданных.
 */
@OptIn(UnstableApi::class)
class DashboardPlayer(player: Player) : ForwardingPlayer(player) {

    private val wrapped = HashMap<Player.Listener, Player.Listener>()

    override fun getMediaMetadata(): MediaMetadata = transform(super.getMediaMetadata())

    override fun addListener(listener: Player.Listener) {
        // Пересылаем ВСЕ события как есть, подменяем только метаданные.
        // Через Proxy, чтобы не потерять ни одно событие интерфейса.
        val proxy = Proxy.newProxyInstance(
            Player.Listener::class.java.classLoader,
            arrayOf(Player.Listener::class.java)
        ) { self, method, args ->
            when (method.name) {
                "equals" -> self === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "DashboardListener"
                "onMediaMetadataChanged" -> {
                    listener.onMediaMetadataChanged(transform(args!![0] as MediaMetadata))
                    null
                }
                else -> try {
                    method.invoke(listener, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.targetException
                }
            }
        } as Player.Listener
        wrapped[listener] = proxy
        super.addListener(proxy)
    }

    override fun removeListener(listener: Player.Listener) {
        super.removeListener(wrapped.remove(listener) ?: listener)
    }

    private fun transform(m: MediaMetadata): MediaMetadata {
        val item = currentMediaItem?.mediaMetadata
        val station = (item?.albumTitle ?: item?.title)?.toString().orEmpty()
        val raw = m.title?.toString()?.trim().orEmpty()
        var artist = m.artist?.toString()?.trim().orEmpty()
        var title = raw

        if (raw.isEmpty() || raw == station || raw == "-") {
            // Станция не передаёт название песни — показываем станцию
            title = station
            artist = LIVE
        } else if (artist.isEmpty() || artist == station) {
            val sep = listOf(" - ", " – ", " — ").map { raw.indexOf(it) }.filter { it > 0 }.minOrNull()
            if (sep != null) {
                artist = raw.substring(0, sep).trim()
                title = raw.substring(sep + 3).trim()
            } else {
                artist = station
            }
        }

        return m.buildUpon()
            .setTitle(title)
            .setDisplayTitle(title)
            .setArtist(artist)
            .setAlbumTitle(station)
            .setArtworkUri(m.artworkUri ?: item?.artworkUri)
            .build()
    }

    companion object {
        const val LIVE = "Прямой эфир"
    }
}
