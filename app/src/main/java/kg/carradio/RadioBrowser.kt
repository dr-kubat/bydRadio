package kg.carradio

import android.content.Context
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Станция из каталога (ещё не добавленная в плитки). */
data class CatalogStation(
    val name: String,
    val url: String,
    val logo: String,
    val country: String,
    val codec: String,
    val bitrate: Int,
    val votes: Int,
    val streams: List<StreamOpt> = emptyList()
) {
    val subtitle: String
        get() = listOf(
            country,
            listOf(codec.uppercase(), if (bitrate > 0) bitrate.toString() else "").filter { it.isNotBlank() }.joinToString(" ")
        ).filter { it.isNotBlank() }.joinToString(" · ")
}

/**
 * Общественный каталог радиостанций radio-browser.info (данные — общественное достояние).
 * Все запросы — только по нажатию, в фоновом потоке.
 */
object RadioBrowser {
    private val SERVERS = listOf("de1", "de2", "fi1", "nl1", "at1").map { "https://$it.api.radio-browser.info" }
    private const val UA = "CarRadio/1.0 (github.com/dr-kubat/bydRadio)"
    private val RU = Locale("ru")

    /** Проверенные станции Кыргызстана: файл в репозитории, правится без пересборки приложения. */
    private const val CURATED_URL = "https://raw.githubusercontent.com/dr-kubat/bydRadio/main/catalog/kg.m3u"

    @Volatile
    private var good: String? = null

    private fun httpGet(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 7000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", UA)
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun api(path: String): String {
        val order = listOfNotNull(good) + SERVERS.shuffled().filter { it != good }
        var last: Exception? = null
        for (base in order) {
            try {
                val text = httpGet(base + path)
                good = base
                return text
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("no server")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun countryName(code: String): String =
        if (code.length == 2) Locale("", code.uppercase()).getDisplayCountry(RU).ifBlank { code } else code

    data class Country(val code: String, val name: String, val count: Int)

    fun countries(): List<Country> {
        val arr = JSONArray(api("/json/countries?hidebroken=true"))
        val out = mutableListOf<Country>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val code = o.optString("iso_3166_1").uppercase()
            val count = o.optInt("stationcount")
            if (code.length == 2 && count > 0) out += Country(code, countryName(code), count)
        }
        return out.distinctBy { it.code }
    }

    fun search(country: String? = null, tag: String? = null, name: String? = null, limit: Int = 150): List<CatalogStation> {
        val q = StringBuilder("/json/stations/search?hidebroken=true&order=votes&reverse=true&limit=$limit")
        country?.let { q.append("&countrycode=").append(enc(it)) }
        tag?.let { q.append("&tag=").append(enc(it)) }
        name?.let { q.append("&name=").append(enc(it)) }
        return parseStations(api(q.toString()))
    }

    private fun parseStations(json: String): List<CatalogStation> {
        val arr = JSONArray(json)
        val out = mutableListOf<CatalogStation>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val url = o.optString("url_resolved").ifBlank { o.optString("url") }.trim()
            val name = o.optString("name").trim()
            if (name.isEmpty() || !url.startsWith("http", ignoreCase = true)) continue
            out += CatalogStation(
                name = name,
                url = url,
                logo = o.optString("favicon").trim().takeIf { it.startsWith("http", ignoreCase = true) } ?: "",
                country = countryName(o.optString("countrycode")),
                codec = o.optString("codec"),
                bitrate = o.optInt("bitrate"),
                votes = o.optInt("votes")
            )
        }
        return out.distinctBy { it.url }
    }

    /** Проверенный список Кыргызстана; без интернета — встроенный в приложение. */
    fun curated(ctx: Context): List<CatalogStation> {
        val text = try {
            httpGet(CURATED_URL)
        } catch (_: Exception) {
            ctx.assets.open("stations.m3u").bufferedReader().use { it.readText() }
        }
        return Playlists.parse(text).map {
            CatalogStation(
                it.name, it.url, it.logo, "Кыргызстан", "",
                it.streams.firstOrNull { s -> s.url == it.url }?.bitrate ?: 0, 0, it.streams
            )
        }
    }

    /** Жанры: тег каталога → название по-русски. */
    val GENRES = listOf(
        "pop" to "Поп", "rock" to "Рок", "dance" to "Танцевальная", "electronic" to "Электронная",
        "house" to "Хаус", "hip hop" to "Хип-хоп", "rnb" to "R&B", "jazz" to "Джаз",
        "classical" to "Классика", "80s" to "Хиты 80-х", "90s" to "Хиты 90-х", "oldies" to "Ретро",
        "chanson" to "Шансон", "russian" to "Русская музыка", "kyrgyz" to "Кыргызская музыка",
        "folk" to "Фолк", "chillout" to "Чилаут", "lounge" to "Лаунж", "ambient" to "Эмбиент",
        "metal" to "Метал", "reggae" to "Регги", "latin" to "Латино", "country" to "Кантри",
        "news" to "Новости", "talk" to "Разговорное", "sport" to "Спорт", "kids" to "Детское",
        "islamic" to "Исламское", "christian" to "Христианское", "instrumental" to "Инструментальная"
    )

    /** Страны, которые показываем первыми. */
    val PINNED_COUNTRIES = listOf("KZ", "UZ", "RU")
}
