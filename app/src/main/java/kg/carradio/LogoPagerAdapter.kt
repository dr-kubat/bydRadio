package kg.carradio

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/**
 * Карусель логотипов станций на главном экране: по бокам видны соседние станции,
 * свайп влево/вправо переключает станцию. Для играющей станции может показываться обложка трека.
 */
class LogoPagerAdapter : RecyclerView.Adapter<LogoPagerAdapter.VH>() {

    var onClick: () -> Unit = {}
    var onLongClick: () -> Unit = {}

    private var items: List<Station> = emptyList()
    private var sig = ""
    private var coverId: String? = null
    private var coverUrl: String? = null

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val logo: ImageView = v.findViewById(R.id.pageLogo)
        val fallback: TextView = v.findViewById(R.id.pageFallback)
    }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<Station>) {
        val s = list.joinToString("\n") { "${it.id}|${it.name}|${it.logo}" }
        if (s == sig) return
        sig = s
        items = list.toList()
        notifyDataSetChanged()
    }

    /** Обложка трека для станции [id] (null — показывать логотип). */
    @android.annotation.SuppressLint("NotifyDataSetChanged")
    fun setCover(id: String?, url: String?) {
        if (id == coverId && url == coverUrl) return
        coverId = id
        coverUrl = url
        notifyDataSetChanged()
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_logo_page, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val s = items[position]
        val cover = if (s.id == coverId) coverUrl else null
        val url = cover ?: s.logo
        h.fallback.text = s.name
        h.fallback.visibility = View.VISIBLE
        LogoLoader.load(h.logo, url, persist = cover == null) { has ->
            h.fallback.visibility = if (has) View.GONE else View.VISIBLE
        }
        h.itemView.setOnClickListener { onClick() }
        h.itemView.setOnLongClickListener { onLongClick(); true }
    }
}
