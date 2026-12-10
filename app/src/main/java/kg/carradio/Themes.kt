package kg.carradio

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.util.TypedValue

/** Цветовые темы приложения. */
object Themes {
    data class Theme(val key: String, val title: String, val style: Int)

    val ALL = listOf(
        Theme("amber", "Янтарная (тёмная)", R.style.Theme_CarRadio),
        Theme("silver", "Серебристая (светлая)", R.style.Theme_CarRadio_Silver),
        Theme("green", "Светло-зелёная", R.style.Theme_CarRadio_Green),
        Theme("atlantis", "Sea Lion · Atlantis Grey", R.style.Theme_CarRadio_Atlantis),
        Theme("tahiti", "Sea Lion · Tahiti Blue", R.style.Theme_CarRadio_Tahiti),
        Theme("aurora", "Sea Lion · Aurora White", R.style.Theme_CarRadio_Aurora)
    )

    private fun prefs(c: Context) = c.getSharedPreferences("carradio", Context.MODE_PRIVATE)

    fun currentKey(c: Context): String = prefs(c).getString("theme", "amber") ?: "amber"

    fun setKey(c: Context, key: String) = prefs(c).edit().putString("theme", key).apply()

    /** Вызывать в onCreate до super.onCreate / setContentView. */
    fun apply(a: Activity) {
        val key = currentKey(a)
        a.setTheme((ALL.find { it.key == key } ?: ALL[0]).style)
    }
}

/** Цвет из текущей темы (R.attr.crAccent и т. п.). */
fun Context.attrColor(attr: Int): Int {
    val tv = TypedValue()
    theme.resolveAttribute(attr, tv, true)
    return tv.data
}

fun Context.attrColors(attr: Int): ColorStateList = ColorStateList.valueOf(attrColor(attr))
