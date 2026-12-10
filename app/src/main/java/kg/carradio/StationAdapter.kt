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

    override fun getItemCount() = items.size + 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_station, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val ctx = h.itemView.context
        val dp = ctx.resources.displayMetrics.density

        if (position == items.size) {
            // Плитка «Добавить станцию»
            h.logo.tag = null
            h.logo.setImageDrawable(null)
            h.logo.visibility = View.GONE
            h.number.text = ""
            h.name.text = ctx.getString(R.string.add_tile)
            h.name.maxLines = 2
            h.name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            h.name.setTextColor(ContextCompat.getColor(ctx, R.color.accent))
            h.card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.bg))
            h.card.strokeColor = ContextCompat.getColor(ctx, R.color.button)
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
        h.number.text = (position + 1).toString()
        h.card.setCardBackgroundColor(
            ContextCompat.getColor(ctx, if (current) R.color.tile_active else R.color.tile)
        )
        h.card.strokeColor = ContextCompat.getColor(ctx, R.color.accent)
        h.card.strokeWidth = if (current) (4 * dp).toInt() else 0
        h.name.setTextColor(ContextCompat.getColor(ctx, if (current) R.color.accent else R.color.text))
        h.card.setOnClickListener { onClick(s) }
        h.card.setOnLongClickListener { onLongClick(s); true }
    }
}
