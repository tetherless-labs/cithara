package com.gesaracino.cithara.ui.offline

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentPendingChangesBinding
import com.gesaracino.cithara.databinding.ItemPendingChangeBinding
import com.gesaracino.cithara.library.outbox.PendingChange
import com.gesaracino.cithara.library.outbox.PendingChangeKind
import com.gesaracino.cithara.library.outbox.PendingChangeState
import com.gesaracino.cithara.library.radio.RadioDeliveryReason
import com.gesaracino.cithara.library.shares.ShareEditReason
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.feedback.ActionFeedback
import com.gesaracino.cithara.ui.section.ScreenViews

/**
 * Changes waiting to sync (OUX-3.09): one row per change with its kind, the item's name where the phone knows it,
 * and where it stands, with Retry (only where a new attempt is safe) and Discard. Reached from the offline sheet
 * and from the account card of Settings. It never shows an id, a server id or an address.
 */
@UnstableApi
class PendingChangesFragment : Fragment() {
    private var binding: FragmentPendingChangesBinding? = null
    private lateinit var viewModel: PendingChangesViewModel

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val b = FragmentPendingChangesBinding.inflate(inflater, container, false)
        binding = b
        viewModel = ViewModelProvider(this, PendingChangesViewModel.Factory())[PendingChangesViewModel::class.java]
        val host = requireActivity() as MainActivity
        host.setSupportActionBar(b.toolbar)
        host.supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
        }
        b.toolbar.setNavigationOnClickListener { host.navController.navigateUp() }

        val adapter = PendingChangesAdapter(viewModel::retry, viewModel::discard)
        b.pendingChangesRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        b.pendingChangesRecyclerView.adapter = adapter
        viewModel.changes.observe(viewLifecycleOwner) { adapter.submitList(it.orEmpty()) }
        viewModel.state.observe(viewLifecycleOwner) { state ->
            ScreenViews.apply(
                state, b.pendingChangesRecyclerView, b.pendingChangesEmptyLayout, b.pendingChangesMessageTextView,
                b.pendingChangesNoticeTextView, R.string.pending_changes_empty,
            )
        }
        viewModel.messages.observe(viewLifecycleOwner) { message ->
            if (message != null) {
                ActionFeedback.show(activity, message.text)
                viewModel.messageShown()
            }
        }
        return b.root
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding = null
    }
}

/** The text of a kind, shared by the list and its tests. */
@StringRes
internal fun PendingChangeKind.label(): Int = when (this) {
    PendingChangeKind.RATING -> R.string.pending_change_kind_rating
    PendingChangeKind.LIKE -> R.string.pending_change_kind_like
    PendingChangeKind.PLAY -> R.string.pending_change_kind_play
    PendingChangeKind.PLAYLIST -> R.string.pending_change_kind_playlist
    PendingChangeKind.SHARE -> R.string.pending_change_kind_share
    PendingChangeKind.PODCAST -> R.string.pending_change_kind_podcast
    PendingChangeKind.RADIO -> R.string.pending_change_kind_radio
    PendingChangeKind.BOOKMARK -> R.string.pending_change_kind_bookmark
    PendingChangeKind.QUEUE -> R.string.pending_change_kind_queue
}

@StringRes
internal fun PendingChangeState.label(): Int = when (this) {
    PendingChangeState.WAITING -> R.string.pending_change_state_waiting
    PendingChangeState.SIGN_IN -> R.string.pending_change_state_sign_in
    PendingChangeState.REFUSED -> R.string.pending_change_state_refused
    PendingChangeState.UNCERTAIN -> R.string.pending_change_state_uncertain
    PendingChangeState.CONFLICT -> R.string.pending_change_state_conflict
}

/**
 * The text of where a change stands. A station change that may never have reached the server (no internet radio, an account that
 * cannot manage stations, no known reason) is not described as refused by the server; every other change keeps the label of its state.
 */
@StringRes
internal fun PendingChange.stateLabel(): Int {
    if (kind == PendingChangeKind.RADIO && state == PendingChangeState.REFUSED) {
        return when (radioReason) {
            RadioDeliveryReason.NOT_SUPPORTED -> R.string.pending_change_state_not_supported
            RadioDeliveryReason.PERMISSION_BEFORE_SEND, RadioDeliveryReason.PERMISSION_AFTER_SEND -> R.string.pending_change_state_not_allowed
            RadioDeliveryReason.REFUSED_BEFORE_SEND, RadioDeliveryReason.REFUSED_AFTER_SEND -> R.string.pending_change_state_refused
            // No reason (an older version of the app) or a local data error: it may never have been sent.
            else -> R.string.pending_change_state_not_saved
        }
    }
    // A station change that waits because the server is not answering normally is not "Waiting" like a plain pending one.
    if (kind == PendingChangeKind.RADIO && state == PendingChangeState.WAITING && radioReason == RadioDeliveryReason.SERVER_PROBLEM) {
        return R.string.pending_change_state_server_problem
    }
    if (shareReason == ShareEditReason.CONFLICT && state == PendingChangeState.REFUSED) {
        return R.string.pending_change_state_share_conflict
    }
    if (shareReason == ShareEditReason.UNRESOLVED && state == PendingChangeState.UNCERTAIN) {
        return R.string.pending_change_state_share_unresolved
    }
    return state.label()
}

private class PendingChangesAdapter(
    private val onRetry: (PendingChange) -> Unit,
    private val onDiscard: (PendingChange) -> Unit,
) : ListAdapter<PendingChange, PendingChangesAdapter.Holder>(Diff) {
    class Holder(val bind: ItemPendingChangeBinding) : RecyclerView.ViewHolder(bind.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemPendingChangeBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val change = getItem(position)
        val b = holder.bind
        val context = b.root.context
        val kind = context.getString(change.kind.label())
        b.pendingChangeKind.text = kind
        b.pendingChangeName.text = change.name
        b.pendingChangeName.isVisible = !change.name.isNullOrBlank()
        b.pendingChangeState.setText(change.stateLabel())
        // The buttons say what they act on, as the rows are alike: "Retry: Rating, Blue in Green".
        val what = change.name?.takeIf { it.isNotBlank() }?.let { context.getString(R.string.pending_change_description, kind, it) } ?: kind
        b.pendingChangeRetry.isVisible = change.canRetry
        b.pendingChangeRetry.contentDescription = context.getString(R.string.pending_change_retry_description, what)
        b.pendingChangeRetry.setOnClickListener { onRetry(change) }
        b.pendingChangeDiscard.contentDescription = context.getString(R.string.pending_change_discard_description, what)
        b.pendingChangeDiscard.setOnClickListener { onDiscard(change) }
    }

    private object Diff : DiffUtil.ItemCallback<PendingChange>() {
        override fun areItemsTheSame(old: PendingChange, new: PendingChange) = old.key == new.key
        override fun areContentsTheSame(old: PendingChange, new: PendingChange) = old == new
    }
}
