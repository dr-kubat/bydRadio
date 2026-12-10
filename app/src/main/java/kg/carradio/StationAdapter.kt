package kg.carradio

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.util.TypedValue
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView

class StationAdapter(
    private val onClick: (Station) -> Unit,
    private val onLongClick: (Station) -> Unit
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

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_station, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val s = items[position]
        val ctx = h.itemView.context
        val current = s.id == currentId
        h.name.text = s.name
        // С логотипом — название мелко внизу, без логотипа — крупно по центру
        LogoLoader.load(h.logo, s.logo) { hasLogo ->
            h.name.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (hasLogo) 16f else 24f)
            h.name.maxLines = if (hasLogo) 1 else 2
        }
        h.number.text = (position + 1).toString()
        h.card.setCardBackgroundColor(
            ContextCompat.getColor(ctx, if (current) R.color.tile_active else R.color.tile)
        )
        h.card.strokeWidth = if (current) (4 * ctx.resources.displayMetrics.density).toInt() else 0
        h.name.setTextColor(ContextCompat.getColor(ctx, if (current) R.color.accent else R.color.text))
        h.card.setOnClickListener { onClick(s) }
        h.card.setOnLongClickListener { onLongClick(s); true }
    }
}
