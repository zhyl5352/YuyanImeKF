package com.yuyan.imemodule.ui.activity

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.yuyan.imemodule.R

class SettingsSearchAdapter(
    private val onClick: (SettingsSearchEntry) -> Unit,
) : RecyclerView.Adapter<SettingsSearchAdapter.ViewHolder>() {

    private val items = ArrayList<SettingsSearchEntry>()

    fun submit(list: List<SettingsSearchEntry>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.sdk_item_settings_search, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(items[position])

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val title: TextView = view.findViewById(R.id.search_item_title)
        private val summary: TextView = view.findViewById(R.id.search_item_summary)

        fun bind(entry: SettingsSearchEntry) {
            title.text = entry.title
            val subtitle = buildString {
                if (entry.category.isNotEmpty()) append(entry.category)
                if (entry.summary.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append(entry.summary)
                }
            }
            summary.text = subtitle
            summary.visibility = if (subtitle.isEmpty()) View.GONE else View.VISIBLE
            itemView.setOnClickListener { onClick(entry) }
        }
    }
}
