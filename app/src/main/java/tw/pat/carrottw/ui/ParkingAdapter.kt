package tw.pat.carrottw.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import tw.pat.carrottw.R
import tw.pat.carrottw.geo.GeoUtils
import tw.pat.carrottw.model.ParkingSpot

class ParkingAdapter(
    private val onSendToComma: (ParkingSpot) -> Unit,
    private val onOpenGoogleMaps: (ParkingSpot) -> Unit
) : RecyclerView.Adapter<ParkingAdapter.VH>() {

    private var items: List<ParkingSpot> = emptyList()

    fun submitList(newItems: List<ParkingSpot>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_parking, parent, false)
        return VH(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position], onSendToComma, onOpenGoogleMaps)
    }

    class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val name: TextView = itemView.findViewById(R.id.tvParkName)
        private val spaces: TextView = itemView.findViewById(R.id.tvParkSpaces)
        private val meta: TextView = itemView.findViewById(R.id.tvParkMeta)
        private val fare: TextView = itemView.findViewById(R.id.tvParkFare)
        private val btnComma: MaterialButton = itemView.findViewById(R.id.btnParkSendComma)
        private val btnGmaps: MaterialButton = itemView.findViewById(R.id.btnParkOpenGmaps)

        fun bind(
            spot: ParkingSpot,
            onSendToComma: (ParkingSpot) -> Unit,
            onOpenGoogleMaps: (ParkingSpot) -> Unit
        ) {
            val ctx = itemView.context
            name.text = spot.name
            val avail = spot.availableSpaces
            val total = spot.totalSpaces
            if (avail != null) {
                spaces.text = if (total != null) "剩 $avail / $total 位" else "剩 $avail 位"
                val colorRes = when {
                    avail <= 0 -> R.color.status_danger
                    avail <= 10 -> R.color.status_warn
                    else -> R.color.status_ok
                }
                spaces.setTextColor(ContextCompat.getColor(ctx, colorRes))
            } else {
                spaces.text = "無即時餘位"
                spaces.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }

            val evTag = if (spot.hasEvCharger) " • 充電樁" else ""
            meta.text = "${GeoUtils.formatDistance(spot.distanceMeters)} • ${spot.sourceCategory}$evTag • ${spot.address}"
            fare.text = spot.fareDescription.ifBlank { "費率未提供" }
            btnComma.setOnClickListener { onSendToComma(spot) }
            btnGmaps.setOnClickListener { onOpenGoogleMaps(spot) }
        }
    }
}
