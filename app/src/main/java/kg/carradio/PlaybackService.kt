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
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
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

        session = MediaSession.Builder(this, DashboardPlayer(player, Locales.wrap(this).getString(R.string.live_air)) { StationStore.covers(this) })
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
class DashboardPlayer(player: Player, private val live: String, private val coversEnabled: () -> Boolean) : ForwardingPlayer(player) {

    private val wrapped = HashMap<Player.Listener, Player.Listener>()

    /** Обложка найдена: заново отдаём метаданные слушателям (шторка, приборная панель, экран). */
    private fun refreshMetadata() {
        val md = mediaMetadata
        wrapped.keys.toList().forEach { it.onMediaMetadataChanged(md) }
    }

    override fun getMediaMetadata(): MediaMetadata = transform(super.getMediaMetadata())

    // Кнопки руля / Bluetooth «назад» и «вперёд» всегда переключают станцию
    // (по умолчанию «назад» сначала перематывает текущий трек в начало)
    override fun seekToPrevious() = seekToPreviousMediaItem()
    override fun seekToNext() = seekToNextMediaItem()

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
        val raw = fixEncoding(m.title?.toString()?.trim().orEmpty())
        var artist = fixEncoding(m.artist?.toString()?.trim().orEmpty())
        var title = raw

        if (raw.isEmpty() || raw == station || raw == "-") {
            // Станция не передаёт название песни — показываем станцию
            title = station
            artist = live
        } else if (artist.isEmpty() || artist == station) {
            val sep = listOf(" - ", " – ", " — ").map { raw.indexOf(it) }.filter { it > 0 }.minOrNull()
            if (sep != null) {
                artist = raw.substring(0, sep).trim()
                title = raw.substring(sep + 3).trim()
            } else {
                artist = station
            }
        }

        var art = m.artworkUri ?: item?.artworkUri
        if (artist != live && title != station && title.isNotBlank() && coversEnabled()) {
            val key = CoverFinder.key(artist, title)
            val found = CoverFinder.cached(key)
            if (found != null) {
                art = Uri.parse(found)
            } else {
                CoverFinder.request(artist, title) { refreshMetadata() }
            }
        }

        return m.buildUpon()
            .setTitle(title)
            .setDisplayTitle(title)
            .setArtist(artist)
            .setAlbumTitle(station)
            .setArtworkUri(art)
            .build()
    }

    companion object {

        private val CP1251: Charset = Charset.forName("windows-1251")
        private val CP1252: Charset = Charset.forName("windows-1252")

        /**
         * Чинит «абракадабру» в названии трека. Плеер читает метаданные потока как UTF-8,
         * а если не вышло — как Latin-1. Станции, которые шлют текст в Windows-1251
         * или дважды перекодированный UTF-8, превращаются в «Ð¡Ò¯...» / «Êûðãûç».
         * Восстанавливаем исходные байты и декодируем правильно.
         */
        fun fixEncoding(s: String): String {
            if (s.isEmpty() || s.none { it.code in 0x80..0xFF || it in "ЃЉЊЌЋЏђ‘’“”•–—™љњќћџ‚„…†‡€‰‹›" }) return s
            if (s.any { it in '\u0400'..'\u04FF' } && s.none { it.code in 0xC0..0xFF }) return s
            val bytes = toOriginalBytes(s) ?: return s
            // 1) дважды закодированный UTF-8
            decodeStrict(bytes, StandardCharsets.UTF_8)?.let { if (hasCyrillic(it)) return it }
            // 2) Windows-1251
            val cp = String(bytes, CP1251)
            return if (hasCyrillic(cp)) cp else s
        }

        /** Символ за символом: U+0000..U+00FF — как есть, остальное — через Windows-1252. */
        private fun toOriginalBytes(s: String): ByteArray? {
            val out = java.io.ByteArrayOutputStream(s.length)
            for (ch in s) {
                if (ch.code <= 0xFF) {
                    out.write(ch.code)
                } else {
                    val b = encodeStrict(ch.toString(), CP1252) ?: return null
                    out.write(b, 0, b.size)
                }
            }
            return out.toByteArray()
        }

        private fun hasCyrillic(t: String) = t.count { it in '\u0400'..'\u04FF' } >= 2

        private fun encodeStrict(s: String, cs: Charset): ByteArray? = try {
            val enc = cs.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val bb = enc.encode(CharBuffer.wrap(s))
            ByteArray(bb.remaining()).also { bb.get(it) }
        } catch (_: Exception) {
            null
        }

        private fun decodeStrict(b: ByteArray, cs: Charset): String? = try {
            cs.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(b)).toString()
        } catch (_: Exception) {
            null
        }
    }
}
