package com.gesaracino.cithara.ui.settings

import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.UIUtil

/** The results of a settings search: the title with the match marked, and where the setting lives. */
class SettingsSearchAdapter(
    private val onClick: (SettingsSearchIndex.Entry) -> Unit,
) : ListAdapter<SettingsSearchIndex.Entry, SettingsSearchAdapter.ViewHolder>(Diff) {
    private var query: String = ""

    /** Sets the results and the text to mark in their titles. */
    fun submit(results: List<SettingsSearchIndex.Entry>, query: String) {
        this.query = query
        // The marked text depends on the query, so rows that stay in the list are bound again.
        submitList(results) { notifyItemRangeChanged(0, itemCount) }
    }

    class ViewHolder(view: android.view.View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.settings_search_result_title)
        val breadcrumb: TextView = view.findViewById(R.id.settings_search_result_breadcrumb)
        val reason: TextView = view.findViewById(R.id.settings_search_result_reason)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(
        LayoutInflater.from(parent.context).inflate(R.layout.item_settings_search_result, parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val entry = getItem(position)
        holder.title.text = highlight(entry.title, query)
        holder.breadcrumb.text = entry.breadcrumb
        // A row the page hides now says, on a second line, when it shows.
        val reason = entry.hiddenReason
        holder.reason.visibility = if (reason == null) android.view.View.GONE else android.view.View.VISIBLE
        if (reason != null) holder.reason.setText(reason)
        holder.itemView.setOnClickListener { onClick(entry) }
    }

    private object Diff : DiffUtil.ItemCallback<SettingsSearchIndex.Entry>() {
        override fun areItemsTheSame(a: SettingsSearchIndex.Entry, b: SettingsSearchIndex.Entry) =
            a.key == b.key && a.title == b.title && a.pageKey == b.pageKey

        override fun areContentsTheSame(a: SettingsSearchIndex.Entry, b: SettingsSearchIndex.Entry) = a == b
    }

    private fun highlight(title: String, query: String): CharSequence {
        val needle = UIUtil.normalizeForSearch(query).trim()
        val normalized = UIUtil.normalizeForSearch(title)
        // Marking works on positions, so it only applies when normalizing did not change the length.
        if (needle.isEmpty() || normalized.length != title.length) return title
        val start = normalized.indexOf(needle)
        if (start < 0) return title
        return SpannableString(title).apply {
            val end = start + needle.length
            setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}
