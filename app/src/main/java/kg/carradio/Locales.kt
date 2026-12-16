package kg.carradio

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

/** Язык интерфейса: русский, кыргызский, казахский, узбекский (латиница). */
object Locales {
    /** Код языка и название на нём самом. */
    val LANGS = listOf(
        "ru" to "Русский",
        "ky" to "Кыргызча",
        "kk" to "Қазақша",
        "uz" to "O‘zbekcha"
    )

    private fun prefs(c: Context) = c.getSharedPreferences("carradio", Context.MODE_PRIVATE)

    fun current(c: Context): String = prefs(c).getString("lang", "ru") ?: "ru"

    /** Сохранить и применить язык (экран перезапустится сам). */
    fun set(c: Context, code: String) {
        prefs(c).edit().putString("lang", code).apply()
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(code))
    }

    /** Контекст с нужным языком — для службы воспроизведения, у которой нет собственной смены языка. */
    fun wrap(base: Context): Context {
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(Locale(current(base)))
        return base.createConfigurationContext(cfg)
    }
}
