package com.gpsultra.app.ui

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.gpsultra.app.databinding.ItemFavoriteBinding
import com.gpsultra.app.databinding.ItemSearchResultBinding
import com.gpsultra.app.databinding.ItemWaypointBinding
import com.gpsultra.app.geo.Geocoding
import com.gpsultra.app.model.Favorite
import com.gpsultra.app.model.Waypoint

class SearchAdapter(private val onClick: (Geocoding.Place) -> Unit) :
    RecyclerView.Adapter<SearchAdapter.VH>() {

    private val items = ArrayList<Geocoding.Place>()

    class VH(val b: ItemSearchResultBinding) : RecyclerView.ViewHolder(b.root)

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<Geocoding.Place>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemSearchResultBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val p = items[position]
        holder.b.resultTitle.text = p.name
        holder.b.resultSubtitle.text = p.detail
        holder.b.resultSubtitle.isVisible = p.detail.isNotBlank()
        holder.b.root.setOnClickListener { onClick(p) }
    }
}

class WaypointAdapter(
    private val items: () -> List<Waypoint>,
    private val isPointToPoint: () -> Boolean,
    private val cb: Callbacks
) : RecyclerView.Adapter<WaypointAdapter.VH>() {

    interface Callbacks {
        fun onWaypointClick(position: Int)
        fun onWaypointDelete(position: Int)
        fun onWaypointStartDrag(holder: RecyclerView.ViewHolder)
    }

    class VH(val b: ItemWaypointBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemWaypointBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items().size

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindViewHolder(holder: VH, position: Int) {
        val list = items()
        val w = list[position]
        val n = list.size
        val p2p = isPointToPoint()
        holder.b.wpIndex.text = (position + 1).toString()
        holder.b.wpIndex.backgroundTintList = ColorStateList.valueOf(roleColor(position, n))
        holder.b.wpTitle.text = when {
            position == 0 -> if (p2p) "Origen" else "Inicio"
            position == n - 1 -> if (p2p) "Destino final" else "Final"
            p2p -> "Destino ${position}"
            else -> "Punto intermedio"
        }
        val pause = if (!p2p && w.pauseSec > 0) " · pausa ${Fmt.duration(w.pauseSec.toDouble())}" else ""
        holder.b.wpSubtitle.text = Fmt.coords(w.lat, w.lon) + pause
        holder.b.root.setOnClickListener { holder.bindingAdapterPosition.takeIf { it >= 0 }?.let(cb::onWaypointClick) }
        holder.b.wpEdit.setOnClickListener { holder.bindingAdapterPosition.takeIf { it >= 0 }?.let(cb::onWaypointClick) }
        holder.b.wpDelete.setOnClickListener { holder.bindingAdapterPosition.takeIf { it >= 0 }?.let(cb::onWaypointDelete) }
        holder.b.wpDrag.setOnTouchListener { _: View, ev: MotionEvent ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) cb.onWaypointStartDrag(holder)
            false
        }
    }

    companion object {
        const val COLOR_START = 0xFF16A34A.toInt()
        const val COLOR_END = 0xFFDC2626.toInt()
        const val COLOR_MID = 0xFF2563EB.toInt()

        fun roleColor(i: Int, n: Int) = when {
            i == 0 -> COLOR_START
            i == n - 1 -> COLOR_END
            else -> COLOR_MID
        }
    }
}

class FavoriteAdapter(
    private val items: List<Favorite>,
    private val cb: Callbacks
) : RecyclerView.Adapter<FavoriteAdapter.VH>() {

    interface Callbacks {
        fun onOpen(f: Favorite)
        fun onSimulate(f: Favorite)
        fun onMore(f: Favorite, anchor: View)
        fun onStartDrag(holder: RecyclerView.ViewHolder)
    }

    class VH(val b: ItemFavoriteBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemFavoriteBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindViewHolder(holder: VH, position: Int) {
        val f = items[position]
        holder.b.favName.text = f.name
        holder.b.favAddress.text = f.address
        holder.b.favAddress.isVisible = f.address.isNotBlank()
        holder.b.favCoords.text = Fmt.coords(f.lat, f.lon)
        holder.b.root.setOnClickListener { cb.onOpen(f) }
        holder.b.favUse.setOnClickListener { cb.onSimulate(f) }
        holder.b.favMore.setOnClickListener { v -> cb.onMore(f, v) }
        holder.b.favDrag.setOnTouchListener { _: View, ev: MotionEvent ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) cb.onStartDrag(holder)
            false
        }
    }
}
