package tw.pat.carrottw.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import tw.pat.carrottw.R
import tw.pat.carrottw.geo.GeoUtils
import tw.pat.carrottw.model.AlertSeverity
import tw.pat.carrottw.model.RoadAlert

class AlertAdapter : RecyclerView.Adapter<AlertAdapter.VH>() {
    private var items: List<RoadAlert> = emptyList()

    fun submitList(newItems: List<RoadAlert>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_alert, parent, false)
        return VH(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val badge: TextView = itemView.findViewById(R.id.tvAlertBadge)
        private val distance: TextView = itemView.findViewById(R.id.tvAlertDistance)
        private val source: TextView = itemView.findViewById(R.id.tvAlertSource)
        private val title: TextView = itemView.findViewById(R.id.tvAlertTitle)
        private val desc: TextView = itemView.findViewById(R.id.tvAlertDesc)

        fun bind(item: RoadAlert) {
            val ctx = itemView.context
            val badgeColor = when (item.severity) {
                AlertSeverity.CRITICAL -> ContextCompat.getColor(ctx, R.color.status_danger)
                AlertSeverity.WARNING -> ContextCompat.getColor(ctx, R.color.status_warn)
                AlertSeverity.INFO -> ContextCompat.getColor(ctx, R.color.accent_blue)
            }
            badge.setBackgroundColor(badgeColor)
            badge.text = "${item.severity.labelZh}｜${item.sourceLabel}"
            distance.text = GeoUtils.formatDistance(item.distanceMeters)
            source.text = listOf(item.roadName, item.direction).filter { it.isNotBlank() }.joinToString(" ")
            title.text = item.title
            desc.text = item.description
        }
    }
}
