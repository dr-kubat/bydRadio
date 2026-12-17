package kg.carradio

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** Один из потоков станции с разным качеством. */
data class StreamOpt(val url: String, val bitrate: Int)

data class Station(
    val id: String,
    var name: String,
    var url: String,
    var logo: String = "",
    var streams: MutableList<StreamOpt> = mutableListOf(),
    var fav: Boolean = false
) {
    /** Битрейт текущего потока, кбит/с (0 — неизвестно). */
    val bitrate: Int get() = streams.firstOrNull { it.url == url }?.bitrate ?: 0
}

private fun streamsToJson(list: List<StreamOpt>): JSONArray {
    val a = JSONArray()
    list.forEach { a.put(JSONObject().put("u", it.url).put("b", it.bitrate)) }
    return a
}

private fun streamsFromJson(a: JSONArray?): MutableList<StreamOpt> {
    val out = mutableListOf<StreamOpt>()
    if (a == null) return out
    for (i in 0 until a.length()) {
        val o = a.optJSONObject(i) ?: continue
        val u = o.optString("u")
        if (u.isNotBlank()) out += StreamOpt(u, o.optInt("b"))
    }
    return out
}

/** Хранение списка станций и настроек. */
object StationStore {
    private const val PREFS = "carradio"
    private const val KEY_STATIONS = "stations"
    private const val KEY_LAST = "last_id"
    private const val KEY_AUTOPLAY = "autoplay"
    private const val KEY_DEFAULTS_VER = "defaults_ver"

    /** Увеличивать при изменении assets/packs/kg.m3u — новые станции и логотипы добавятся и при обновлении. */
    private const val DEFAULTS_VERSION = 6

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun newId(): String = UUID.randomUUID().toString()

    fun load(c: Context): MutableList<Station> {
        val p = prefs(c)
        if (!p.contains(KEY_STATIONS)) {
            // Первый запуск: список пустой, станции добавятся после выбора стран (applyPacks)
            return mutableListOf()
        }
        val result = readSaved(c)
        if (p.getInt(KEY_DEFAULTS_VER, 1) < DEFAULTS_VERSION) {
            val byUrl = result.associateBy { it.url }
            // Обновление набора «из коробки» касается только Кыргызстана (им пользовались до выбора стран)
            loadPack(c, "kg").forEach { d ->
                val existing = byUrl[d.url] ?: result.firstOrNull { r -> d.streams.any { it.url == r.url } }
                if (existing == null) {
                    result += d
                } else {
                    if (existing.logo.isEmpty()) existing.logo = d.logo
                    if (existing.streams.isEmpty()) existing.streams = d.streams.toMutableList()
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
                result += Station(
                    o.getString("id"), o.getString("name"), o.getString("url"), o.optString("logo", ""),
                    streamsFromJson(o.optJSONArray("streams")),
                    o.optBoolean("fav", false)
                )
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun save(c: Context, list: List<Station>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("logo", it.logo)
                    .put("streams", streamsToJson(it.streams)).put("fav", it.fav)
            )
        }
        prefs(c).edit().putString(KEY_STATIONS, arr.toString()).apply()
    }

    /** Набор станций страны — файл assets/packs/<код>.m3u (порядок = популярность). */
    private fun loadPack(c: Context, code: String): MutableList<Station> = try {
        val text = c.assets.open("packs/$code.m3u").bufferedReader().use { it.readText() }
        Playlists.parse(text).map { Station(newId(), it.name, it.url, it.logo, it.streams.toMutableList()) }.toMutableList()
    } catch (_: Exception) {
        mutableListOf()
    }

    // ---------------------------------------------------------------- первый запуск: язык и страны

    /** Страны, наборы которых можно добавить, и их порядок в выборе. */
    val PACKS = listOf("ru", "kg", "uz", "kz")

    private const val KEY_ONBOARDED = "onboarded"
    private const val KEY_LANG_SET = "lang_set"

    /** Показывать выбор языка и стран только на «чистой» установке; у тех, у кого станции уже есть, ничего не меняется. */
    fun needsOnboarding(c: Context): Boolean {
        val p = prefs(c)
        if (p.getBoolean(KEY_ONBOARDED, false)) return false
        if (p.contains(KEY_STATIONS)) {
            p.edit().putBoolean(KEY_ONBOARDED, true).apply()
            return false
        }
        return true
    }

    fun languageChosen(c: Context) = prefs(c).getBoolean(KEY_LANG_SET, false)
    fun markLanguageChosen(c: Context) = prefs(c).edit().putBoolean(KEY_LANG_SET, true).apply()
    fun finishOnboarding(c: Context) = prefs(c).edit().putBoolean(KEY_ONBOARDED, true).apply()

    /**
     * Добавить в основной список станции выбранных стран. Самые популярные сверху:
     * при нескольких странах первые места всех стран идут вперемешку (1-я, 1-я, 1-я, 2-я…).
     * Уже имеющиеся станции (по ссылке) не дублируются. Возвращает число добавленных.
     */
    fun applyPacks(c: Context, codes: List<String>): Int {
        val list = load(c)
        val have = list.map { it.url }.toMutableSet()
        val packs = codes.map { loadPack(c, it) }
        var added = 0
        val maxLen = packs.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (pack in packs) {
                val s = pack.getOrNull(i) ?: continue
                if (have.add(s.url)) {
                    list += s
                    added++
                }
            }
        }
        save(c, list)
        prefs(c).edit().putInt(KEY_DEFAULTS_VER, DEFAULTS_VERSION).apply()
        return added
    }

    // ---------------------------------------------------------------- каталог и «недавно удалённые»

    private const val KEY_DELETED = "deleted"

    /** Добавить станцию из каталога (если такой ссылки ещё нет). */
    fun addStation(
        c: Context, name: String, url: String, logo: String,
        bitrate: Int = 0, streams: List<StreamOpt> = emptyList()
    ) {
        val list = load(c)
        if (list.none { it.url == url }) {
            val opts = when {
                streams.isNotEmpty() -> streams.toMutableList()
                bitrate > 0 -> mutableListOf(StreamOpt(url, bitrate))
                else -> mutableListOf()
            }
            list += Station(newId(), name, url, logo, opts)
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

    /** Плитки: false — все станции, true — только избранные. */
    fun favMode(c: Context): Boolean = prefs(c).getBoolean("fav_mode", false)
    fun setFavMode(c: Context, v: Boolean) = prefs(c).edit().putBoolean("fav_mode", v).apply()

    /** Сколько плиток избранных помещается на экране (6, 9, 12 или своё число). */
    fun favCount(c: Context): Int = prefs(c).getInt("fav_count", 12)
    fun setFavCount(c: Context, v: Int) = prefs(c).edit().putInt("fav_count", v.coerceIn(1, 30)).apply()

    /** Размер кнопок: 0 — крупные, 1 — средние, 2 — мелкие. */
    fun btnSize(c: Context): Int = prefs(c).getInt("btn_size", 0)
    fun setBtnSize(c: Context, v: Int) = prefs(c).edit().putInt("btn_size", v).apply()

    fun snow(c: Context): Boolean = prefs(c).getBoolean("snow", true)
    fun setSnow(c: Context, v: Boolean) = prefs(c).edit().putBoolean("snow", v).apply()
    fun covers(c: Context): Boolean = prefs(c).getBoolean("covers", false)
    fun setCovers(c: Context, v: Boolean) = prefs(c).edit().putBoolean("covers", v).apply()

    fun autoplay(c: Context): Boolean = prefs(c).getBoolean(KEY_AUTOPLAY, true)
    fun setAutoplay(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_AUTOPLAY, v).apply()
}

/** Одна запись из плейлиста. */
data class Entry(val name: String, val url: String, val logo: String = "", val streams: List<StreamOpt> = emptyList())

/** Разбор M3U / PLS / простого текста «Название | URL» или просто списка ссылок. */
object Playlists {
    private val URL_RE = Regex("""https?://[^\s"'<>|]+""", RegexOption.IGNORE_CASE)
    private val ATTR_RE = Regex("""([\w-]+)\s*=\s*"([^"]*)"""")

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
        var pendingStreams: List<StreamOpt> = emptyList()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                val attrs = ATTR_RE.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                pendingLogo = attrs["tvg-logo"] ?: ""
                // streams="url@битрейт url@битрейт"
                pendingStreams = (attrs["streams"] ?: "").split(' ').mapNotNull { part ->
                    val i = part.lastIndexOf('@')
                    if (i > 0) StreamOpt(part.substring(0, i), part.substring(i + 1).toIntOrNull() ?: 0) else null
                }
                // Название — после запятой, которая идёт после атрибутов
                pendingName = line.replace(ATTR_RE, "").substringAfter(",", "").trim().ifEmpty { null }
                continue
            }
            if (line.startsWith("#")) continue
            val m = URL_RE.find(line) ?: continue
            val url = m.value.trimEnd(',', ';', ')', ']', '.')
            val before = line.substring(0, m.range.first)
                .trim().trimEnd('|', ',', ';', '-', '=', ':', '\t', '—').trim()
            val name = pendingName ?: before.ifEmpty { null } ?: hostName(url)
            result += Entry(name, url, pendingLogo, pendingStreams)
            pendingName = null
            pendingLogo = ""
            pendingStreams = emptyList()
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
