package kg.carradio

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

data class Station(val id: String, var name: String, var url: String, var logo: String = "")

/** Хранение списка станций и настроек. */
object StationStore {
    private const val PREFS = "carradio"
    private const val KEY_STATIONS = "stations"
    private const val KEY_LAST = "last_id"
    private const val KEY_AUTOPLAY = "autoplay"
    private const val KEY_DEFAULTS_VER = "defaults_ver"

    /** Увеличивать при изменении assets/stations.m3u — новые станции и логотипы добавятся и при обновлении. */
    private const val DEFAULTS_VERSION = 4

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun newId(): String = UUID.randomUUID().toString()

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
            val byUrl = result.associateBy { it.url }
            loadDefaults(c).forEach { d ->
                val existing = byUrl[d.url]
                if (existing == null) {
                    result += d
                } else if (existing.logo.isEmpty()) {
                    existing.logo = d.logo
                }
            }
            save(c, result)
            p.edit().putInt(KEY_DEFAULTS_VER, DEFAULTS_VERSION).apply()
        }
        return result
    }

    private fun readSaved(c: Context): MutableList<Station> {
        val result = mutableListOf<Station>()
        try {
            val arr = JSONArray(prefs(c).getString(KEY_STATIONS, "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                result += Station(o.getString("id"), o.getString("name"), o.getString("url"), o.optString("logo", ""))
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun save(c: Context, list: List<Station>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("logo", it.logo))
        }
        prefs(c).edit().putString(KEY_STATIONS, arr.toString()).apply()
    }

    /** Станции «из коробки» — файл assets/stations.m3u. */
    private fun loadDefaults(c: Context): MutableList<Station> = try {
        val text = c.assets.open("stations.m3u").bufferedReader().use { it.readText() }
        Playlists.parse(text).map { Station(newId(), it.name, it.url, it.logo) }.toMutableList()
    } catch (_: Exception) {
        mutableListOf()
    }

    // ---------------------------------------------------------------- каталог и «недавно удалённые»

    private const val KEY_DELETED = "deleted"

    /** Добавить станцию из каталога (если такой ссылки ещё нет). */
    fun addStation(c: Context, name: String, url: String, logo: String) {
        val list = load(c)
        if (list.none { it.url == url }) {
            list += Station(newId(), name, url, logo)
            save(c, list)
        }
        removeDeleted(c, url)
    }

    /** Убрать станцию по ссылке; она попадёт в «Недавно удалённые». */
    fun removeByUrl(c: Context, url: String) {
        val list = load(c)
        val s = list.find { it.url == url } ?: return
        list.remove(s)
        save(c, list)
        addDeleted(c, s)
    }

    fun deleted(c: Context): MutableList<Station> {
        val result = mutableListOf<Station>()
        try {
            val arr = JSONArray(prefs(c).getString(KEY_DELETED, "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                result += Station(o.getString("id"), o.getString("name"), o.getString("url"), o.optString("logo", ""))
            }
        } catch (_: Exception) {
        }
        return result
    }

    private fun saveDeleted(c: Context, list: List<Station>) {
        val arr = JSONArray()
        list.take(40).forEach {
            arr.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("logo", it.logo))
        }
        prefs(c).edit().putString(KEY_DELETED, arr.toString()).apply()
    }

    fun addDeleted(c: Context, s: Station) {
        val list = deleted(c)
        list.removeAll { it.url == s.url }
        list.add(0, s)
        saveDeleted(c, list)
    }

    fun removeDeleted(c: Context, url: String) {
        val list = deleted(c)
        if (list.removeAll { it.url == url }) saveDeleted(c, list)
    }

    fun lastId(c: Context): String? = prefs(c).getString(KEY_LAST, null)
    fun setLastId(c: Context, id: String) = prefs(c).edit().putString(KEY_LAST, id).apply()

    fun autoplay(c: Context): Boolean = prefs(c).getBoolean(KEY_AUTOPLAY, true)
    fun setAutoplay(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_AUTOPLAY, v).apply()
}

/** Одна запись из плейлиста. */
data class Entry(val name: String, val url: String, val logo: String = "")

/** Разбор M3U / PLS / простого текста «Название | URL» или просто списка ссылок. */
object Playlists {
    private val URL_RE = Regex("""https?://[^\s"'<>|]+""", RegexOption.IGNORE_CASE)
    private val LOGO_RE = Regex("""tvg-logo\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)

    fun parse(text: String): List<Entry> {
        val result = mutableListOf<Entry>()

        if (text.contains("[playlist]", ignoreCase = true)) {
            val files = sortedMapOf<Int, String>()
            val titles = mutableMapOf<Int, String>()
            Regex("""(?im)^\s*File(\d+)\s*=\s*(.+?)\s*$""").findAll(text).forEach {
                files[it.groupValues[1].toInt()] = it.groupValues[2]
            }
            Regex("""(?im)^\s*Title(\d+)\s*=\s*(.+?)\s*$""").findAll(text).forEach {
                titles[it.groupValues[1].toInt()] = it.groupValues[2]
            }
            files.forEach { (k, url) -> result += Entry(titles[k] ?: hostName(url), url) }
            if (result.isNotEmpty()) return result
        }

        var pendingName: String? = null
        var pendingLogo = ""
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pendingLogo = LOGO_RE.find(line)?.groupValues?.get(1) ?: ""
                // Название — после запятой, которая идёт после атрибутов
                val attrsEnd = LOGO_RE.find(line)?.range?.last ?: 0
                pendingName = line.substring(attrsEnd).substringAfter(",", "").trim().ifEmpty { null }
                continue
            }
            if (line.startsWith("#")) continue
            val m = URL_RE.find(line) ?: continue
            val url = m.value.trimEnd(',', ';', ')', ']', '.')
            val before = line.substring(0, m.range.first)
                .trim().trimEnd('|', ',', ';', '-', '=', ':', '\t', '—').trim()
            val name = pendingName ?: before.ifEmpty { null } ?: hostName(url)
            result += Entry(name, url, pendingLogo)
            pendingName = null
            pendingLogo = ""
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
            Playlists.parse(text).firstOrNull()?.url ?: url
        } catch (_: Exception) {
            url
        }
    }
}
