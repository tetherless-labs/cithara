package com.gesaracino.cithara.ui.fragment

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.settings.RowKind
import com.gesaracino.cithara.ui.settings.SettingsCardDecoration
import com.gesaracino.cithara.ui.settings.SettingsSearchAdapter
import com.gesaracino.cithara.ui.settings.SettingsSearchIndex

/**
 * The results of a settings search, shown in place of the Settings list while the search is open.
 * [SettingsFragment] owns the search field and hands each query to [setQuery]; a tap on a result
 * goes back to it, which closes the search and opens that page at that setting.
 */
class SettingsSearchFragment : Fragment(R.layout.fragment_settings_search) {
    private var query = ""
    private var index: SettingsSearchIndex? = null
    private var status: TextView? = null
    private lateinit var adapter: SettingsSearchAdapter

    val currentQuery: String get() = query

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        query = savedInstanceState?.getString(STATE_QUERY).orEmpty()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        status = view.findViewById(R.id.settings_search_status)
        adapter = SettingsSearchAdapter { entry ->
            (parentFragment as? SettingsFragment)?.openSearchResult(entry)
        }
        view.findViewById<RecyclerView>(R.id.settings_search_results).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@SettingsSearchFragment.adapter
            itemAnimator = null
            addItemDecoration(SettingsCardDecoration(context) { list ->
                List(list.adapter?.itemCount ?: 0) { RowKind.CARD }
            })
        }
        // Built from the tree the Settings list shows, so flavor rules already apply to it.
        // Rows the page hides now are listed with when they show (the page's own rules).
        val host = parentFragment as? SettingsFragment
        index = host?.searchRoot()?.let { root ->
            SettingsSearchIndex(root, hiddenRule = { key -> host.searchHiddenRule(key) })
        }
        refresh()
    }

    override fun onDestroyView() {
        status = null
        index = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_QUERY, query)
    }

    fun setQuery(query: String) {
        if (this.query == query) return
        this.query = query
        if (view != null) refresh()
    }

    private fun refresh() {
        val trimmed = query.trim()
        val results = index?.search(trimmed).orEmpty()
        adapter.submit(results, trimmed)
        status?.text = when {
            trimmed.isEmpty() -> getString(R.string.settings_search_hint_empty)
            results.isEmpty() -> getString(R.string.settings_search_no_match, trimmed)
            else -> resources.getQuantityString(R.plurals.settings_search_results, results.size, results.size)
        }
    }

    companion object {
        private const val STATE_QUERY = "settings_search_query"
    }
}
