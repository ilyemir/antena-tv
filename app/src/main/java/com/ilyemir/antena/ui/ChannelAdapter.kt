package com.ilyemir.antena.ui

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.ilyemir.antena.R
import com.ilyemir.antena.data.Channel
import java.util.Locale

/**
 * Sıfır tahsisli, klasik RecyclerView kanal listesi adaptörü.
 * D-pad odağı değiştikçe amber şerit ve metin rengini anında günceller.
 */
class ChannelAdapter(
    private val onSelect: (Channel) -> Unit,
) : RecyclerView.Adapter<ChannelAdapter.VH>() {

    private var items: List<Channel> = emptyList()
    private var currentChannelNumber: Int = -1
    private var showGroupLabels: Boolean = false

    fun submit(list: List<Channel>, currentNumber: Int, showGroups: Boolean) {
        items = list
        currentChannelNumber = currentNumber
        showGroupLabels = showGroups
        notifyDataSetChanged()
    }

    fun updateCurrentChannel(number: Int) {
        val prevIdx = items.indexOfFirst { it.number == currentChannelNumber }
        val nextIdx = items.indexOfFirst { it.number == number }
        currentChannelNumber = number
        if (prevIdx >= 0) notifyItemChanged(prevIdx)
        if (nextIdx >= 0 && nextIdx != prevIdx) notifyItemChanged(nextIdx)
    }

    fun indexOfChannel(number: Int): Int = items.indexOfFirst { it.number == number }

    fun getItemAt(position: Int): Channel? = items.getOrNull(position)

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_channel, parent, false)
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position], currentChannelNumber, showGroupLabels)
    }

    inner class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val indicator: View = itemView.findViewById(R.id.row_indicator)
        private val numberView: TextView = itemView.findViewById(R.id.row_number)
        private val nameView: TextView = itemView.findViewById(R.id.row_name)
        private val groupView: TextView = itemView.findViewById(R.id.row_group)
        private val liveDot: TextView = itemView.findViewById(R.id.row_live_dot)

        private val accentColor = ContextCompat.getColor(itemView.context, R.color.antena_accent)
        private val primaryColor = ContextCompat.getColor(itemView.context, R.color.antena_text_primary)
        private val secondaryColor = ContextCompat.getColor(itemView.context, R.color.antena_text_secondary)

        private var boundChannel: Channel? = null
        private var isCurrent = false

        init {
            itemView.setOnClickListener {
                boundChannel?.let(onSelect)
            }
            itemView.setOnFocusChangeListener { _, hasFocus ->
                applyVisualState(hasFocus)
            }
        }

        fun bind(channel: Channel, currentNumber: Int, showGroups: Boolean) {
            boundChannel = channel
            isCurrent = channel.number == currentNumber
            numberView.text = String.format(Locale.US, "%02d", channel.number)
            nameView.text = channel.name
            liveDot.visibility = if (isCurrent) View.VISIBLE else View.GONE
            if (showGroups && !isCurrent) {
                groupView.text = channel.group
                groupView.visibility = View.VISIBLE
            } else {
                groupView.visibility = View.GONE
            }
            applyVisualState(itemView.hasFocus())
        }

        private fun applyVisualState(focused: Boolean) {
            indicator.setBackgroundColor(if (focused) accentColor else Color.TRANSPARENT)
            numberView.setTextColor(if (focused || isCurrent) accentColor else secondaryColor)
            nameView.setTextColor(if (focused || isCurrent) primaryColor else secondaryColor)
        }
    }
}
