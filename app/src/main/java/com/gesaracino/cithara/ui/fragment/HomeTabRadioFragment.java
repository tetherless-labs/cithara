package com.gesaracino.cithara.ui.fragment;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.viewmodel.PullState;
import com.gesaracino.cithara.ui.section.SectionState;
import androidx.lifecycle.MutableLiveData;
import com.gesaracino.cithara.ui.section.ListRetry;
import android.content.ComponentName;
import android.os.Bundle;
import android.os.Handler;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.databinding.FragmentHomeTabRadioBinding;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.interfaces.ScrollToTop;
import com.gesaracino.cithara.interfaces.RadioCallback;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.adapter.InternetRadioStationAdapter;
import com.gesaracino.cithara.ui.dialog.RadioEditorDialog;
import com.gesaracino.cithara.ui.section.RadioTabViews;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.RadioViewModel;
import com.google.common.util.concurrent.ListenableFuture;

@UnstableApi
public class HomeTabRadioFragment extends Fragment implements ClickCallback, RadioCallback, ScrollToTop {
    private static final String TAG = "HomeTabRadioFragment";

    private FragmentHomeTabRadioBinding bind;
    private MainActivity activity;
    private RadioViewModel radioViewModel;

    private InternetRadioStationAdapter internetRadioStationAdapter;
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentHomeTabRadioBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        radioViewModel = new ViewModelProvider(requireActivity()).get(RadioViewModel.class);

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        requireActivity().getSupportFragmentManager().setFragmentResultListener(RadioEditorDialog.REQUEST_KEY, getViewLifecycleOwner(), (requestKey, result) -> {
            onDismiss();
        });

        init();
        initRadioStationView();
    }

    @Override
    public void onStart() {
        super.onStart();

        initializeMediaBrowser();
    }

    @Override
    public void onStop() {
        releaseMediaBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }

    private void init() {
        // Pull to refresh, as on the Music tab. The station list is the part that scrolls, so the
        // gesture starts only when it is at its top.
        bind.homeRadioSwipeRefresh.setOnChildScrollUpCallback((parent, child) ->
                bind.internetRadioStationRecyclerView.canScrollVertically(-1));
        ListRetry.onTap(bind.internetRadioStationMessageRetry, R.string.home_title_internet_radio_station,
                radioViewModel.getPull()::pullByTap);

        bind.internetRadioStationPreTextView.setOnClickListener(v -> {
            RadioEditorDialog dialog = new RadioEditorDialog(this);
            dialog.show(activity.getSupportFragmentManager(), null);
        });

        bind.internetRadioStationTitleTextView.setOnLongClickListener(v -> {
            radioViewModel.refreshInternetRadioStations();
            return true;
        });

        bind.hideSectionButton.setOnClickListener(v -> Preferences.setRadioSectionHidden());
    }

    private void initRadioStationView() {
        bind.internetRadioStationRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.internetRadioStationRecyclerView.setHasFixedSize(true);

        internetRadioStationAdapter = new InternetRadioStationAdapter(this, station -> {
            if (station.getPendingKey() == null || station.getPendingRevision() == null) return;
            com.gesaracino.cithara.library.radio.RadioOutboxBridge.discard(station.getPendingKey(), station.getPendingRevision(), discarded -> {
                if (!discarded) com.gesaracino.cithara.ui.feedback.ActionFeedback.show(getActivity(), com.gesaracino.cithara.R.string.radio_conflict_discard_failed);
            });
        }, station -> {
            if (station.getPendingKey() == null || station.getPendingRevision() == null) return;
            com.gesaracino.cithara.library.radio.RadioOutboxBridge.keepOnDevice(station.getPendingKey(), station.getPendingRevision(), kept -> {
                com.gesaracino.cithara.ui.feedback.ActionFeedback.show(getActivity(), kept
                        ? com.gesaracino.cithara.R.string.radio_kept_on_device : com.gesaracino.cithara.R.string.radio_keep_failed);
                // The saved stations now hold the station of the device (or the change as it is): show them again.
                if (radioViewModel != null) radioViewModel.reloadInternetRadioStations();
            });
        });
        bind.internetRadioStationRecyclerView.setAdapter(internetRadioStationAdapter);
        radioViewModel.getInternetRadioStations().observe(getViewLifecycleOwner(), internetRadioStations -> {
            if (internetRadioStations != null) internetRadioStationAdapter.setItems(internetRadioStations);
        });

        // The stations, with a notice over them when they could not be refreshed; a message when there are
        // none to show; "No stations yet" when the server has none (the title names a list: it is only shown with
        // stations).
        radioViewModel.getState().observe(getViewLifecycleOwner(), state -> {
            RadioTabViews.apply(state, bind.internetRadioStationTitleRow, bind.internetRadioStationRecyclerView,
                    bind.emptyRadioStationLayout, bind.internetRadioStationMessageLayout,
                    bind.internetRadioStationMessageTextView, bind.internetRadioStationNoticeTextView);
            showNothingSaved();
        });
        radioViewModel.getPull().getState().observe(getViewLifecycleOwner(), pull -> showNothingSaved());

        // Sends again a request that failed once the app leaves offline mode.
        com.gesaracino.cithara.library.server.ActiveServer.serverIdLiveData().observe(getViewLifecycleOwner(), server ->
                radioViewModel.onServerChanges(com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().getCounts().getValue()));
        com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().countsLiveData().observe(getViewLifecycleOwner(), radioViewModel::onServerChanges);
        com.gesaracino.cithara.database.AppDatabase.getInstance().outboxDao().observeRadio().observe(getViewLifecycleOwner(),
                rows -> radioViewModel.onRadioChanged(com.gesaracino.cithara.library.server.ActiveServer.current()));
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), radioViewModel::onReconnects);

        radioViewModel.loadInternetRadioStations();
        // After the views' own observers: the bar is silent while the page speaks.
        PullBinding.bind(this, bind.homeRadioSwipeRefresh, radioViewModel.getPull(), true, pageSpeaks);
    }

    /** With nothing to show the tab also says what a pull found and offers Retry. */
    private void showNothingSaved() {
        SectionState state = radioViewModel.getState().getValue();
        PullState pull = radioViewModel.getPull().getState().getValue();
        if (bind == null || state == null || pull == null) return;
        pageSpeaks.setValue(RadioTabViews.applyPull(state, pull, bind.internetRadioStationMessageLayout,
                bind.internetRadioStationMessageTextView, bind.internetRadioStationMessageRetry));
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    @Override
    public void onInternetRadioStationClick(Bundle bundle) {
        MediaManager.startRadio(mediaBrowserListenableFuture, bundle.getParcelable(Constants.INTERNET_RADIO_STATION_OBJECT));
        activity.setBottomSheetInPeek(true);
    }

    @Override
    public void onInternetRadioStationLongClick(Bundle bundle) {
        RadioEditorDialog dialog = new RadioEditorDialog(new RadioCallback() {
            @Override
            public void onDismiss() {
                radioViewModel.reloadInternetRadioStations();
            }
        });
        dialog.setArguments(bundle);
        dialog.show(activity.getSupportFragmentManager(), null);
    }

    @Override
    public void onDismiss() {
        new Handler().postDelayed(() -> {
            if (radioViewModel != null)
                radioViewModel.reloadInternetRadioStations();
        }, 1000);
    }

    @Override
    public void scrollToTop() {
        if (bind != null) bind.internetRadioStationRecyclerView.scrollToPosition(0);
    }
}
