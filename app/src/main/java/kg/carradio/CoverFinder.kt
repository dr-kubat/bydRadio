package kg.carradio

import android.os.Handler
import android.os.Looper
import android.util.LruCache
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Поиск обложки альбома по «Исполнитель — Название» в каталоге iTunes Search
 * (бесплатный, без ключа). Работает только если включено в настройках.
 * Результаты (в том числе «не найдено») запоминаются, повторно трафик не тратится.
 */
object CoverFinder {
    private const val NONE = ""
    private val cache = LruCache<String, String>(300)
    private val pending = HashSet<String>()
    private val pool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun key(artist: String, title: String) = "${artist.trim().lowercase()}|${title.trim().lowercase()}"

    /** Ссылка на обложку, если уже найдена; null — ещё не искали или не нашли. */
    fun cached(key: String): String? = cache.get(key)?.takeIf { it.isNotEmpty() }

    /** Запустить поиск, если для этого трека его ещё не было. [onFound] — в главном потоке. */
    fun request(artist: String, title: String, onFound: () -> Unit) {
        val k = key(artist, title)
        synchronized(pending) {
            if (cache.get(k) != null || !pending.add(k)) return
        }
        pool.execute {
            val url = try { search(artist, title) } catch (_: Exception) { null }
            synchronized(pending) { pending.remove(k) }
            if (url != null) cache.put(k, url) else cache.put(k, NONE)
            if (url != null) main.post { onFound() }
        }
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    private fun search(artist: String, title: String): String? {
        val term = URLEncoder.encode("$artist $title", "UTF-8")
        val conn = URL("https://itunes.apple.com/search?term=$term&media=music&entity=song&limit=5").openConnection() as HttpURLConnection
        conn.connectTimeout = 6000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", "CarRadio/1.0")
        val text = try {
            if (conn.responseCode != 200) return null
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        val results = JSONObject(text).optJSONArray("results") ?: return null
        val a = norm(artist)
        val t = norm(title)
        for (i in 0 until results.length()) {
            val o = results.getJSONObject(i)
            val ra = norm(o.optString("artistName"))
            val rt = norm(o.optString("trackName"))
            val artistOk = ra.isNotEmpty() && (ra.contains(a) || a.contains(ra) || a.split(' ').any { it.length > 2 && ra.contains(it) })
            val titleOk = rt.isNotEmpty() && (rt.contains(t) || t.contains(rt))
            if (artistOk && titleOk) {
                val art = o.optString("artworkUrl100")
                if (art.isNotBlank()) return art.replace("100x100bb", "600x600bb")
            }
        }
        return null
    }
}
