package kg.carradio

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

data class Station(val id: String, var name: String, var url: String)

/** Хранение списка станций и настроек. */
object StationStore {
    private const val PREFS = "carradio"
    private const val KEY_STATIONS = "stations"
    private const val KEY_LAST = "last_id"
    private const val KEY_AUTOPLAY = "autoplay"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun newId(): String = UUID.randomUUID().toString()

    /** Увеличивать при изменении assets/stations.m3u — новые станции добавятся и при обновлении. */
    private const val DEFAULTS_VERSION = 2
    private const val KEY_DEFAULTS_VER = "defaults_ver"

    fun load(c: Context): MutableList<Station> {
        val p = prefs(c)
        if (!p.contains(KEY_STATIONS)) {
            val defaults = loadDefaults(c)
            save(c, defaults)
            p.edit().putInt(KEY_DEFAULTS_VER, DEFAULTS_VERSION).apply()
            return defaults
        }
        val result = readSaved(c)
        if (p.getInt(KEY_DEFAULTS_VER, 1) < DEFAULTS_VERSION) {
            val urls = result.map { it.url }.toMutableSet()
            loadDefaults(c).forEach { if (urls.add(it.url)) result += it }
            save(c, result)
            p.edit().putInt(KEY_DEFAULTS_VER, DEFAULTS_VERSION).apply()
        }
        return result
    }

    private fun readSaved(c: Context): MutableList<Station> {
        val p = prefs(c)
        val result = mutableListOf<Station>()
        try {
            val arr = JSONArray(p.getString(KEY_STATIONS, "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                result += Station(o.getString("id"), o.getString("name"), o.getString("url"))
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun save(c: Context, list: List<Station>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url))
        }
        prefs(c).edit().putString(KEY_STATIONS, arr.toString()).apply()
    }

    /** Станции «из коробки» — файл assets/stations.m3u. */
    private fun loadDefaults(c: Context): MutableList<Station> = try {
        val text = c.assets.open("stations.m3u").bufferedReader().use { it.readText() }
        Playlists.parse(text).map { Station(newId(), it.first, it.second) }.toMutableList()
    } catch (_: Exception) {
        mutableListOf()
    }

    fun lastId(c: Context): String? = prefs(c).getString(KEY_LAST, null)
    fun setLastId(c: Context, id: String) = prefs(c).edit().putString(KEY_LAST, id).apply()

    fun autoplay(c: Context): Boolean = prefs(c).getBoolean(KEY_AUTOPLAY, true)
    fun setAutoplay(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_AUTOPLAY, v).apply()
}

/** Разбор M3U / PLS / простого текста «Название | URL» или просто списка ссылок. */
object Playlists {
    private val URL_RE = Regex("""https?://[^\s"'<>|]+""", RegexOption.IGNORE_CASE)

    fun parse(text: String): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()

        if (text.contains("[playlist]", ignoreCase = true)) {
            val files = sortedMapOf<Int, String>()
            val titles = mutableMapOf<Int, String>()
            Regex("""(?im)^\s*File(\d+)\s*=\s*(.+?)\s*$""").findAll(text).forEach {
                files[it.groupValues[1].toInt()] = it.groupValues[2]
            }
            Regex("""(?im)^\s*Title(\d+)\s*=\s*(.+?)\s*$""").findAll(text).forEach {
                titles[it.groupValues[1].toInt()] = it.groupValues[2]
            }
            files.forEach { (k, url) -> result += (titles[k] ?: hostName(url)) to url }
            if (result.isNotEmpty()) return result
        }

        var pendingName: String? = null
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pendingName = line.substringAfter(",", "").trim().ifEmpty { null }
                continue
            }
            if (line.startsWith("#")) continue
            val m = URL_RE.find(line) ?: continue
            val url = m.value.trimEnd(',', ';', ')', ']', '.')
            val before = line.substring(0, m.range.first)
                .trim().trimEnd('|', ',', ';', '-', '=', ':', '\t', '—').trim()
            val name = pendingName ?: before.ifEmpty { null } ?: hostName(url)
            result += name to url
            pendingName = null
        }
        return result
    }

    fun hostName(url: String): String = try {
        Uri.parse(url).host ?: url
    } catch (_: Exception) {
        url
    }
}

/** Если ссылка ведёт на плейлист (.pls/.m3u), достаём из него реальный адрес потока. */
object StreamResolver {
    private fun isPlaylist(url: String): Boolean {
        val path = (Uri.parse(url).path ?: return false).lowercase()
        return path.endsWith(".pls") || path.endsWith(".m3u")
    }

    /** Вызывать только в фоновом потоке. */
    fun resolve(url: String): String {
        if (!isPlaylist(url)) return url
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "CarRadio/1.0")
            val text = conn.inputStream.bufferedReader().use { r ->
                val buf = CharArray(65536)
                val n = r.read(buf)
                if (n > 0) String(buf, 0, n) else ""
            }
            conn.disconnect()
            Playlists.parse(text).firstOrNull()?.second ?: url
        } catch (_: Exception) {
            url
        }
    }
}
