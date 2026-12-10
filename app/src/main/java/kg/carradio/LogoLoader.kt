package kg.carradio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Загрузка логотипов станций: память + файловый кэш, чтобы в машине
 * без интернета логотипы тоже были видны.
 */
object LogoLoader {
    private val memory = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    /** Показать логотип в [view]. [onResult] вызывается в главном потоке: true — логотип есть. */
    fun load(view: ImageView, url: String, onResult: (Boolean) -> Unit = {}) {
        view.tag = url
        if (url.isBlank()) {
            view.setImageDrawable(null)
            view.visibility = View.GONE
            onResult(false)
            return
        }
        memory.get(url)?.let {
            show(view, it)
            onResult(true)
            return
        }
        view.setImageDrawable(null)
        view.visibility = View.GONE
        onResult(false)
        val ctx = view.context.applicationContext
        pool.execute {
            val bmp = fetch(ctx, url)
            main.post {
                if (view.tag == url && bmp != null) {
                    show(view, bmp)
                    onResult(true)
                }
            }
        }
    }

    private fun show(view: ImageView, bmp: Bitmap) {
        view.setImageBitmap(bmp)
        view.visibility = View.VISIBLE
    }

    private fun cacheFile(ctx: Context, url: String) =
        File(File(ctx.filesDir, "logos").apply { mkdirs() }, url.hashCode().toUInt().toString() + ".img")

    private fun fetch(ctx: Context, url: String): Bitmap? {
        val file = cacheFile(ctx, url)
        if (!file.exists() || file.length() == 0L) {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 10000
                conn.setRequestProperty("User-Agent", "CarRadio/1.0")
                conn.inputStream.use { input ->
                    val tmp = File(file.path + ".tmp")
                    tmp.outputStream().use { input.copyTo(it) }
                    tmp.renameTo(file)
                }
                conn.disconnect()
            } catch (_: Exception) {
                return null
            }
        }
        return decode(file)?.also { memory.put(url, it) }
    }

    /** Уменьшаем картинку примерно до 300 px, чтобы не тратить память. */
    private fun decode(file: File): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 300) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (_: Exception) {
        null
    }
}
