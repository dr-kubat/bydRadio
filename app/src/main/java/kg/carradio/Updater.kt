package kg.carradio

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Обновление приложения из релизов GitHub. */
object Updater {
    private const val LATEST = "https://api.github.com/repos/dr-kubat/bydRadio/releases/latest"

    data class Release(val code: Int, val name: String, val apkUrl: String, val notes: String)

    fun currentCode(): Int = BuildConfig.VERSION_CODE

    /** Последний опубликованный релиз или null. Вызывать в фоновом потоке. */
    fun fetchLatest(): Release? = try {
        val conn = URL(LATEST).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "CarRadio")
        val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        conn.disconnect()
        val code = json.getString("tag_name").trimStart('v', 'V').toInt()
        val assets = json.getJSONArray("assets")
        var apk: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.getString("name").endsWith(".apk")) apk = a.getString("browser_download_url")
        }
        apk?.let { Release(code, json.optString("name", "v$code"), it, json.optString("body", "")) }
    } catch (_: Exception) {
        null
    }

    /** Скачивает APK. [onProgress] получает 0..100 (или -1, если размер неизвестен). Фоновый поток. */
    fun download(ctx: Context, url: String, onProgress: (Int) -> Unit): File {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        val file = File(dir, "CarRadio.apk")
        var target = url
        var conn: HttpURLConnection
        // GitHub отдаёт файл через перенаправление на другой сервер
        var hops = 0
        while (true) {
            conn = URL(target).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "CarRadio")
            val code = conn.responseCode
            if (code in 300..399 && hops < 5) {
                target = conn.getHeaderField("Location")
                conn.disconnect()
                hops++
                continue
            }
            if (code != 200) throw IllegalStateException("HTTP $code")
            break
        }
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            file.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var last = -2
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val p = if (total > 0) (done * 100 / total).toInt() else -1
                    if (p != last) { last = p; onProgress(p) }
                }
            }
        }
        conn.disconnect()
        return file
    }

    /** true — разрешение на установку есть; false — открыли настройки, чтобы его выдать. */
    fun ensureInstallAllowed(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
            )
            return false
        }
        return true
    }

    fun install(activity: Activity, file: File) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
        activity.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
