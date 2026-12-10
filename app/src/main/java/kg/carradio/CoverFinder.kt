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
 * Поиск обложки по «Исполнитель — Название». Источники по очереди, пока кто-то не найдёт:
 * iTunes → Deezer → Яндекс Музыка (неофициальный API) → MusicBrainz/Cover Art Archive.
 * Работает только если включено в настройках.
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

    /** Совпадение найденного трека с искомым: и исполнитель, и название. */
    private fun matches(artist: String, title: String, ra0: String, rt0: String): Boolean {
        val a = norm(artist)
        val t = norm(title)
        val ra = norm(ra0)
        val rt = norm(rt0)
        val artistOk = ra.isNotEmpty() && (ra.contains(a) || a.contains(ra) || a.split(' ').any { it.length > 2 && ra.contains(it) })
        val titleOk = rt.isNotEmpty() && (rt.contains(t) || t.contains(rt))
        return artistOk && titleOk
    }

    private fun get(url: String, headers: Map<String, String> = emptyMap(), method: String = "GET"): String? {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 6000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", "CarRadio/1.0 (github.com/dr-kubat/bydRadio)")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        return try {
            if (conn.responseCode != 200) null
            else if (method == "HEAD") "" else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun search(artist: String, title: String): String? {
        val sources = listOf<(String, String) -> String?>(::itunes, ::deezer, ::yandex, ::musicBrainz)
        for (src in sources) {
            val r = try { src(artist, title) } catch (_: Exception) { null }
            if (r != null) return r
        }
        return null
    }

    private fun itunes(artist: String, title: String): String? {
        val text = get("https://itunes.apple.com/search?term=${enc("$artist $title")}&media=music&entity=song&limit=5") ?: return null
        val results = JSONObject(text).optJSONArray("results") ?: return null
        for (i in 0 until results.length()) {
            val o = results.getJSONObject(i)
            if (matches(artist, title, o.optString("artistName"), o.optString("trackName"))) {
                val art = o.optString("artworkUrl100")
                if (art.isNotBlank()) return art.replace("100x100bb", "600x600bb")
            }
        }
        return null
    }

    private fun deezer(artist: String, title: String): String? {
        val text = get("https://api.deezer.com/search?q=${enc("$artist $title")}&limit=5") ?: return null
        val data = JSONObject(text).optJSONArray("data") ?: return null
        for (i in 0 until data.length()) {
            val o = data.getJSONObject(i)
            val ra = o.optJSONObject("artist")?.optString("name").orEmpty()
            if (matches(artist, title, ra, o.optString("title"))) {
                val alb = o.optJSONObject("album") ?: continue
                val art = alb.optString("cover_xl").ifBlank { alb.optString("cover_big") }
                if (art.isNotBlank()) return art
            }
        }
        return null
    }

    /** Неофициальный API Яндекс Музыки (поиск без авторизации); может перестать работать. */
    private fun yandex(artist: String, title: String): String? {
        val text = get(
            "https://api.music.yandex.net/search?text=${enc("$artist $title")}&type=track&page=0&nocorrect=false",
            mapOf("X-Yandex-Music-Client" to "YandexMusicAndroid/24023231")
        ) ?: return null
        val tracks = JSONObject(text).optJSONObject("result")?.optJSONObject("tracks")?.optJSONArray("results") ?: return null
        for (i in 0 until minOf(tracks.length(), 5)) {
            val o = tracks.getJSONObject(i)
            val artists = o.optJSONArray("artists")
            val names = (0 until (artists?.length() ?: 0)).joinToString(" ") { artists!!.getJSONObject(it).optString("name") }
            if (matches(artist, title, names, o.optString("title"))) {
                val cover = o.optString("coverUri").ifBlank { o.optString("ogImage") }
                if (cover.isNotBlank()) return "https://" + cover.removePrefix("https://").replace("%%", "600x600")
            }
        }
        return null
    }

    /** MusicBrainz находит релиз, Cover Art Archive отдаёт обложку (проверяем, что она есть). */
    private fun musicBrainz(artist: String, title: String): String? {
        val q = "recording:\"${title.replace("\"", "")}\" AND artist:\"${artist.replace("\"", "")}\""
        val text = get("https://musicbrainz.org/ws/2/recording/?query=${enc(q)}&fmt=json&limit=5") ?: return null
        val recs = JSONObject(text).optJSONArray("recordings") ?: return null
        var tried = 0
        for (i in 0 until recs.length()) {
            val o = recs.getJSONObject(i)
            val credit = o.optJSONArray("artist-credit")
            val names = (0 until (credit?.length() ?: 0)).joinToString(" ") { credit!!.getJSONObject(it).optString("name") }
            if (!matches(artist, title, names, o.optString("title"))) continue
            val rels = o.optJSONArray("releases") ?: continue
            for (j in 0 until rels.length()) {
                if (tried++ >= 3) return null
                val url = "https://coverartarchive.org/release/${rels.getJSONObject(j).optString("id")}/front-500"
                if (get(url, method = "HEAD") != null) return url
            }
        }
        return null
    }
}
