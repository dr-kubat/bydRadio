package kg.carradio

import android.annotation.SuppressLint
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView

/**
 * Плитки станций. Последняя плитка — «+ Добавить станцию».
 */
class StationAdapter(
    private val onClick: (Station) -> Unit,
    private val onLongClick: (Station) -> Unit,
    private val onAdd: () -> Unit
) : RecyclerView.Adapter<StationAdapter.VH>() {

    private var items: List<Station> = emptyList()
    private var currentId: String? = null
    private var showAdd = true
    private var itemHeight = 0

    /** Плитка «Добавить» нужна только в режиме «все станции». */
    @SuppressLint("NotifyDataSetChanged")
    fun setShowAdd(v: Boolean) {
        if (v != showAdd) { showAdd = v; notifyDataSetChanged() }
    }

    /** Высота плитки в px; 0 — стандартная (118 dp). */
    @SuppressLint("NotifyDataSetChanged")
    fun setItemHeight(px: Int) {
        if (px != itemHeight) { itemHeight = px; notifyDataSetChanged() }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val card = v as MaterialCardView
        val name: TextView = v.findViewById(R.id.name)
        val number: TextView = v.findViewById(R.id.number)
        val logo: ImageView = v.findViewById(R.id.logo)
    }

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<Station>) {
        items = list.toList()
        notifyDataSetChanged()
    }

    @SuppressLint("NotifyDataSetChanged")
    fun setCurrent(id: String?) {
        if (id != currentId) {
            currentId = id
            notifyDataSetChanged()
        }
    }

    override fun getItemCount() = items.size + if (showAdd) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_station, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val ctx = h.itemView.context
        val dp = ctx.resources.displayMetrics.density
        h.card.layoutParams = h.card.layoutParams.apply {
            height = if (itemHeight > 0) itemHeight else (118 * dp).toInt()
        }

        if (showAdd && position == items.size) {
            // Плитка «Добавить станцию»
            h.logo.tag = null
            h.logo.setImageDrawable(null)
            h.logo.visibility = View.GONE
            h.number.text = ""
            h.name.text = ctx.getString(R.string.add_tile)
            h.name.maxLines = 2
            h.name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            h.name.setTextColor(ctx.attrColor(R.attr.crAccent))
            h.card.setCardBackgroundColor(ctx.attrColor(R.attr.crBg))
            h.card.strokeColor = ctx.attrColor(R.attr.crButton)
            h.card.strokeWidth = (2 * dp).toInt()
            h.card.setOnClickListener { onAdd() }
            h.card.setOnLongClickListener(null)
            return
        }

        val s = items[position]
        val current = s.id == currentId
        h.name.text = s.name
        // С логотипом — название мелко внизу, без логотипа — крупно по центру
        LogoLoader.load(h.logo, s.logo) { hasLogo ->
            h.name.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (hasLogo) 15f else 22f)
            h.name.maxLines = if (hasLogo) 1 else 2
        }
        h.number.text = (if (s.fav) "★ " else "") + (position + 1)
        h.card.setCardBackgroundColor(
            ctx.attrColor(if (current) R.attr.crTileActive else R.attr.crTile)
        )
        h.card.strokeColor = ctx.attrColor(R.attr.crAccent)
        h.card.strokeWidth = if (current) (4 * dp).toInt() else 0
        h.name.setTextColor(ctx.attrColor(if (current) R.attr.crAccent else R.attr.crText))
        h.card.setOnClickListener { onClick(s) }
        h.card.setOnLongClickListener { onLongClick(s); true }
    }
}
