package com.gesaracino.cithara.ui.fragment;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.appcompat.app.AlertDialog;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.FragmentLoginBinding;
import com.gesaracino.cithara.library.outbox.UnsentChanges;
import com.gesaracino.cithara.model.Server;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.repository.ServerRepository;
import com.gesaracino.cithara.repository.SystemRepository;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.login.LoginActivity;
import com.gesaracino.cithara.ui.server.LastUsedServer;
import com.gesaracino.cithara.ui.server.LocalNetworkPermission;
import com.gesaracino.cithara.ui.server.OfflineEntry;
import com.gesaracino.cithara.ui.server.OfflineEntryRule;
import com.gesaracino.cithara.ui.server.OfflineSession;
import com.gesaracino.cithara.ui.server.ServerActionsHost;
import com.gesaracino.cithara.ui.server.ServerActionsSheet;
import com.gesaracino.cithara.ui.server.ServerCardAdapter;
import com.gesaracino.cithara.ui.server.ServerListViewModel;
import com.gesaracino.cithara.ui.server.ServerStatus;
import com.gesaracino.cithara.ui.server.ServerStatusFormat;
import com.gesaracino.cithara.ui.server.ServerSignIn;
import com.gesaracino.cithara.ui.server.SignedInSession;
import com.gesaracino.cithara.ui.server.SignInCallback;
import com.gesaracino.cithara.core.network.ConnectionStatus;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.LoginViewModel;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The server list: one card per saved server, each with its status. A tap signs in, the
 * button of the card opens its actions, and the add, edit and duplicate forms open in
 * {@link LoginActivity} and answer with the server they saved.
 */
@UnstableApi
public class LoginFragment extends Fragment implements ServerCardAdapter.Listener, ServerActionsHost {
    private static final String TAG = "LoginFragment";

    private FragmentLoginBinding bind;
    private boolean deviceOffline = false;
    private LoginViewModel loginViewModel;
    private ServerListViewModel listViewModel;
    private LastUsedServer lastUsedServer;

    private ServerCardAdapter serverAdapter;
    private List<Server> servers = Collections.emptyList();

    // Where the sign-in gets its repository: a test points it at one that knows nothing of the database.
    @VisibleForTesting
    Supplier<SystemRepository> systemRepositoryFactory = SystemRepository::new;
    private AlertDialog consentDialog;

    // Reads a saved server by id off the main thread and answers with it (null when missing); a test fakes it.
    @VisibleForTesting
    BiConsumer<String, Consumer<Server>> serverLookup = (id, onFound) -> new ServerRepository().findById(id, onFound);

    // "Open offline": whether it is offered, and what it writes. A test points them at fakes.
    @VisibleForTesting
    OfflineEntry offlineEntry = OfflineEntry.shared;
    @VisibleForTesting
    Supplier<OfflineSession> offlineSessionFactory = () -> OfflineSession.inApp(this::saveServerPreference);

    private ActivityResultLauncher<Intent> serverFormLauncher;
    private ActivityResultLauncher<String> localNetworkLauncher;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        serverFormLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), this::onServerFormResult);
        localNetworkLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(), granted -> onLocalNetworkPermissionResult());
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        loginViewModel = new ViewModelProvider(requireActivity()).get(LoginViewModel.class);
        listViewModel = new ViewModelProvider(this).get(ServerListViewModel.class);
        lastUsedServer = LastUsedServer.inApp();

        bind = FragmentLoginBinding.inflate(inflater, container, false);
        View view = bind.getRoot();

        initServerListView();
        initOverflowMenu();
        initButtons();
        initEdgeToEdge();

        return view;
    }

    @Override
    public void onDestroyView() {
        // A question left open would outlive the screen: it is answered as a Cancel.
        if (consentDialog != null) consentDialog.dismiss();
        super.onDestroyView();
        bind = null;
    }

    private void initServerListView() {
        bind.serverListRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));

        serverAdapter = new ServerCardAdapter(this);
        bind.serverListRecyclerView.setAdapter(serverAdapter);

        loginViewModel.getServerList().observe(getViewLifecycleOwner(), saved -> {
            servers = saved;
            // Checks the servers that were not checked yet or were edited, so a rotation does not check again.
            listViewModel.ensureChecked(saved);
            showServers();
        });
        listViewModel.getStatuses().observe(getViewLifecycleOwner(), statuses -> {
            showServers();
            if (!statuses.containsValue(ServerStatus.Checking.INSTANCE)) {
                bind.swipeRefresh.setRefreshing(false);
            }
        });
        listViewModel.getSigningIn().observe(getViewLifecycleOwner(), serverId -> showServers());

        // No network: one line at the top says so. The cards do not say "can't reach it" (the view model checks nothing then).
        NetworkGraph.getOfflineMode().statusLiveData().observe(getViewLifecycleOwner(), status -> {
            deviceOffline = status == ConnectionStatus.NoNetwork.INSTANCE;
            showServers();
        });
        // Back online: every server is checked again, with no pull.
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(),
                reconnects -> listViewModel.onReconnects(reconnects, servers));

        bind.swipeRefresh.setOnRefreshListener(() -> {
            if (servers.isEmpty()) {
                bind.swipeRefresh.setRefreshing(false);
            } else {
                listViewModel.refresh(servers);
            }
        });

        loginViewModel.getSignInRequest().observe(getViewLifecycleOwner(), id -> {
            if (id == null) return;
            loginViewModel.requestSignIn(null);
            signInToSaved(id);
        });

        loginViewModel.getLoginSucceeded().observe(getViewLifecycleOwner(), succeeded -> {
            if (!Boolean.TRUE.equals(succeeded)) return;
            loginViewModel.setLoginSucceeded(false);
            ((MainActivity) requireActivity()).goFromLogin();
        });
    }

    private void showServers() {
        if (bind == null) return;

        boolean empty = servers.isEmpty();
        bind.serverListRecyclerView.setVisibility(empty ? View.GONE : View.VISIBLE);
        bind.serverListEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        bind.serverListOfflineLine.setVisibility(deviceOffline && !empty ? View.VISIBLE : View.GONE);
        // With no server the screen is the welcome of the first run.
        bind.loginTitle.setText(empty ? R.string.server_list_welcome_title : R.string.server_list_title);
        bind.loginSubtitle.setText(empty ? R.string.server_list_welcome_subtitle : R.string.server_list_subtitle);
        // The empty state has its own button.
        if (empty) bind.newLoginButton.hide(); else bind.newLoginButton.show();

        Map<String, ServerStatus> statuses = listViewModel.getStatuses().getValue();
        String signingIn = listViewModel.getSigningIn().getValue();
        String lastUsed = lastUsedServer.get();

        List<ServerCardAdapter.Row> rows = new ArrayList<>(servers.size());
        for (Server server : servers) {
            String id = server.getServerId();
            rows.add(new ServerCardAdapter.Row(
                    server,
                    id.equals(lastUsed),
                    statuses == null ? null : statuses.get(id),
                    id.equals(signingIn)));
        }
        serverAdapter.submitList(rows);
    }

    private void initOverflowMenu() {
        bind.loginOverflow.setOnClickListener(anchor -> {
            PopupMenu menu = new PopupMenu(requireContext(), anchor);
            menu.inflate(R.menu.login_overflow_menu);
            menu.setOnMenuItemClickListener(item -> {
                int id = item.getItemId();
                if (id == R.id.action_restore_backup) {
                    openPage(LoginActivity.BACKUPS_FRAGMENT);
                } else if (id == R.id.action_permissions) {
                    openPage(LoginActivity.PERMISSIONS_FRAGMENT);
                } else if (id == R.id.action_theme) {
                    openPage(LoginActivity.THEMES_FRAGMENT);
                } else {
                    return false;
                }
                return true;
            });
            menu.show();
        });
    }

    private void initButtons() {
        bind.newLoginButton.setOnClickListener(v -> openServerForm(LoginActivity.SERVER_MODE_ADD, null));
        bind.serverListEmptyAdd.setOnClickListener(v -> openServerForm(LoginActivity.SERVER_MODE_ADD, null));
        bind.restoreBackupButton.setOnClickListener(v -> openPage(LoginActivity.BACKUPS_FRAGMENT));
    }

    private void initEdgeToEdge() {
        // The button and the end of the list stay above the navigation bar.
        ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) bind.newLoginButton.getLayoutParams();
        final int baseBottomMargin = params.bottomMargin;
        ViewCompat.setOnApplyWindowInsetsListener(bind.newLoginButton, (v, windowInsets) -> {
            Insets systemInsets = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars());
            params.bottomMargin = baseBottomMargin + systemInsets.bottom;
            v.setLayoutParams(params);
            return windowInsets;
        });

        final int basePaddingBottom = bind.serverListScroll.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(bind.serverListScroll, (v, windowInsets) -> {
            Insets systemInsets = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars());
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), basePaddingBottom + systemInsets.bottom);
            return windowInsets;
        });
    }

    /** Opens one page of {@link LoginActivity} on its own. */
    private void openPage(int page) {
        Intent citharaIntent = new Intent(requireActivity(), LoginActivity.class);
        citharaIntent.putExtra("HIDE_TOPAPPBAR_LAYOUT", false);
        citharaIntent.putExtra(LoginActivity.EXTRA_SELECT_FRAGMENT, page);
        startActivity(citharaIntent);
    }

    private void openServerForm(String mode, @Nullable String serverId) {
        openServerForm(mode, serverId, false);
    }

    private void openServerForm(String mode, @Nullable String serverId, boolean focusPassword) {
        Intent citharaIntent = new Intent(requireActivity(), LoginActivity.class);
        citharaIntent.putExtra("HIDE_TOPAPPBAR_LAYOUT", true);
        citharaIntent.putExtra(LoginActivity.EXTRA_SELECT_FRAGMENT, LoginActivity.SERVERS_FRAGMENT);
        citharaIntent.putExtra(LoginActivity.EXTRA_SERVER_MODE, mode);
        citharaIntent.putExtra(LoginActivity.EXTRA_SERVER_ID, serverId);
        citharaIntent.putExtra(LoginActivity.EXTRA_FOR_RESULT, true);
        citharaIntent.putExtra(LoginActivity.EXTRA_FOCUS_PASSWORD, focusPassword);
        serverFormLauncher.launch(citharaIntent);
    }

    @VisibleForTesting
    void onServerFormResult(ActivityResult result) {
        Intent data = result.getData();
        if (result.getResultCode() != Activity.RESULT_OK || data == null) return;

        // The form answers with the id only (no password in the Intent): the saved row is read from the table.
        String savedId = data.getStringExtra(LoginActivity.RESULT_SERVER_ID);
        if (savedId == null || !data.getBooleanExtra(LoginActivity.RESULT_SIGN_IN, false)) return;
        signInToSaved(savedId);
    }

    private void signInToSaved(@NonNull String savedId) {
        serverLookup.accept(savedId, saved -> {
            // Not found: nothing to sign in to; the list shows whatever is saved.
            if (saved != null) onMainThread(() -> signIn(saved));
        });
    }

    @Override
    public void onSignIn(@NonNull Server server) {
        signIn(server);
    }

    @Override
    public void onMoreActions(@NonNull Server server) {
        if (getChildFragmentManager().findFragmentByTag(ServerActionsSheet.TAG) != null) return;
        ServerActionsSheet.newInstance(server.getServerId()).show(getChildFragmentManager(), ServerActionsSheet.TAG);
    }

    @Override
    public void onSignInAction(@NonNull Server server) {
        signIn(server);
    }

    @Override
    public void onEditAction(@NonNull Server server) {
        openServerForm(LoginActivity.SERVER_MODE_EDIT, server.getServerId());
    }

    @Override
    public void onDuplicateAction(@NonNull Server server) {
        openServerForm(LoginActivity.SERVER_MODE_DUPLICATE, server.getServerId());
    }

    @Override
    public void onDeleteAction(@NonNull Server server) {
        // Counted off the main thread first: the dialog names the unsent changes the delete discards.
        UnsentChanges.shared.countAsync(server.getServerId(), unsent -> {
            if (!isAdded() || getActivity() == null) return;
            showDeleteDialog(server, unsent);
        });
    }

    private void showDeleteDialog(@NonNull Server server, int unsent) {
        String message = getString(R.string.server_delete_message);
        if (unsent > 0) {
            message += " " + getResources().getQuantityString(R.plurals.unsent_changes_discarded, unsent, unsent);
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.server_delete_title, server.getServerName()))
                .setMessage(message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.server_delete_confirm, (dialog, which) -> {
                    // The same delete as always: it also removes what was saved for the server.
                    loginViewModel.deleteServer(server);
                    lastUsedServer.forget(server.getServerId());
                    ActionFeedback.show(getActivity(), R.string.la_server_toast_deleted);
                })
                .show();
    }

    /**
     * Signs in to {@code server}: the flow a tap on a server has always started. Every sign-in comes
     * here (a tap, the actions sheet, the form's "Save and sign in"). A server with no password opens
     * the form on it instead. A local server on Android 17 or
     * later first asks for "Nearby devices", and signs in whatever the answer is.
     * The sign-in uses the server's one address.
     */
    private void signIn(Server server) {
        // One sign-in at a time: the taps meanwhile are ignored.
        if (listViewModel.getSigningIn().getValue() != null || listViewModel.getPendingSignIn() != null) return;

        // A server restored from a backup has no password: ask for it, and the form signs in once it is typed.
        if (ServerSignIn.needsPassword(server)) {
            openServerForm(LoginActivity.SERVER_MODE_EDIT, server.getServerId(), true);
            return;
        }

        if (LocalNetworkPermission.needsRequest(requireContext(), Arrays.asList(server.getAddress()))) {
            listViewModel.setPendingSignIn(server);
            localNetworkLauncher.launch(LocalNetworkPermission.PERMISSION);
            return;
        }
        startSignIn(server);
    }

    private void onLocalNetworkPermissionResult() {
        Server server = listViewModel.getPendingSignIn();
        listViewModel.setPendingSignIn(null);
        if (server != null && isAdded() && bind != null) startSignIn(server);
    }

    private void startSignIn(Server server) {
        if (listViewModel.getSigningIn().getValue() != null) return;
        listViewModel.setSigningIn(server.getServerId());

        saveServerPreference(server);

        systemRepositoryFactory.get().checkUserCredential(signInCallback(server));
    }

    private void saveServerPreference(Server server) {
        saveServerPreference(server.getServerId(), server.getAddress(), server.getUsername(), server.getPassword(), server.isLowSecurity(), server.getClientCert(), server.getCustomHeaders());
    }

    /**
     * "Open offline": the sign-in could not reach the server, which has a saved library and a stored
     * secret. The session is saved as a sign-in saves it, marked unverified, and the app opens on
     * what is saved. Nothing is sent; the next authenticated answer verifies the session.
     */
    private void openOffline(Server server) {
        if (!isAdded() || bind == null) return;
        if (listViewModel.getSigningIn().getValue() != null || listViewModel.getPendingSignIn() != null) return;
        offlineSessionFactory.get().enter(server);
        loginViewModel.setLoginSucceeded(true);
    }

    /** The failed sign-in's message, with "Open offline" when it is offered, else with "Try again". */
    private void showSignInFailure(Server server, ServerStatus status) {
        if (!isAdded()) return;
        String message = ServerStatusFormat.message(requireContext(), status);
        Runnable retry = () -> {
            if (isAdded() && bind != null) signIn(server);
        };
        // The library lookup is only made for a failure that could allow the entry.
        if (!OfflineEntryRule.allowed(status, !ServerSignIn.needsPassword(server), true)) {
            ActionFeedback.show(getActivity(), message, R.string.action_feedback_retry, retry);
            return;
        }
        offlineEntry.offeredAsync(server, status, offered -> {
            if (!isAdded() || getActivity() == null) return;
            if (offered) {
                ActionFeedback.show(getActivity(), message, ActionFeedback.OPEN_OFFLINE_LABEL, () -> openOffline(server));
            } else {
                ActionFeedback.show(getActivity(), message, R.string.action_feedback_retry, retry);
            }
        });
    }

    /** The answer of a sign-in to {@code server}, for the token sign-in and for the one the user agreed to. */
    private SignInCallback signInCallback(Server server) {
        final long askedIn = SignedInSession.endedCount();
        return new SignInCallback(
                server.getServerId(),
                lastUsedServer,
                () -> onMainThread(() -> {
                    listViewModel.setSigningIn(null);
                    // The session this sign-in was asked in has ended meanwhile: its answer changes nothing.
                    if (askedIn != SignedInSession.endedCount()) return;
                    com.gesaracino.cithara.library.LibraryGraph.onOutboxAuthenticated(server.getServerId());
                    new PlaylistRepository().refreshAllPlaylists();
                    loginViewModel.setLoginSucceeded(true);
                }),
                (exception, status) -> onMainThread(() -> {
                    if (askedIn != SignedInSession.endedCount()) {
                        listViewModel.setSigningIn(null);
                        return;
                    }
                    resetServerPreference();

                    listViewModel.setSigningIn(null);
                    listViewModel.report(server, status);

                    // The sentence comes from the status (its sign-in hint, or the cause of the failed connection), never from the exception's own text.
                    showSignInFailure(server, status);
                }),
                NetworkGraph::isDeviceConnected,
                refusal -> onMainThread(() -> {
                    if (askedIn != SignedInSession.endedCount()) listViewModel.setSigningIn(null);
                    else askPasswordConsent(server, refusal);
                }));
    }

    // The answer of a sign-in may come from any thread (see SignInNegotiator); the screen and its
    // LiveData are for the main one. Already there, it runs at once, as before.
    private static void onMainThread(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) action.run();
        else new Handler(Looper.getMainLooper()).post(action);
    }

    /**
     * The server refused the token method and its address is plain HTTP, so nothing but the token
     * ping was sent. The password goes only if the user agrees; the sign-in stays "in progress"
     * (taps on the cards are ignored) until the answer.
     */
    private void askPasswordConsent(Server server, Exception refusal) {
        if (!isAdded() || bind == null) {
            declinePasswordMethod(server, refusal);
            return;
        }
        // One answer: a button, or the dialog going away some other way (back, outside, the view destroyed) is a Cancel.
        final boolean[] answered = {false};
        consentDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.signin_password_consent_title)
                .setMessage(R.string.signin_password_consent_body)
                .setNegativeButton(R.string.signin_password_consent_cancel, (dialog, which) -> {
                    answered[0] = true;
                    declinePasswordMethod(server, refusal);
                })
                .setPositiveButton(R.string.signin_password_consent_continue, (dialog, which) -> {
                    answered[0] = true;
                    // The password method only, one ping. The method is saved when the server accepts it.
                    systemRepositoryFactory.get().checkUserCredentialWithPassword(signInCallback(server));
                })
                .setOnDismissListener(dialog -> {
                    consentDialog = null;
                    if (!answered[0]) {
                        answered[0] = true;
                        declinePasswordMethod(server, refusal);
                    }
                })
                .show();
    }

    /** The user did not agree: the sign-in ends as a failed one, with nothing more sent and nothing saved for the server. */
    private void declinePasswordMethod(Server server, Exception refusal) {
        resetServerPreference();
        listViewModel.setSigningIn(null);
        listViewModel.report(server, ServerStatus.fromError(refusal));
    }

    private void saveServerPreference(String serverId, String server, String user, String password, boolean isLowSecurity, String clientCert, String customHeaders) {
        // A sign-in starts a session that is not "opened offline".
        Preferences.setSessionUnverified(false);
        Preferences.setServerId(serverId);
        Preferences.setServer(server);
        Preferences.setUser(user);
        Preferences.setPassword(password);
        Preferences.setLowSecurity(isLowSecurity);
        Preferences.setClientCert(clientCert);
        Preferences.setCustomHeaders(customHeaders);

        App.getSubsonicClientInstance(true);
    }

    private void resetServerPreference() {
        Preferences.setSessionUnverified(false);
        Preferences.setServerId(null);
        Preferences.setServer(null);
        Preferences.setUser(null);
        Preferences.setPassword(null);
        Preferences.setToken(null);
        Preferences.setSalt(null);
        Preferences.setLowSecurity(false);
        Preferences.setClientCert(null);
        Preferences.setCustomHeaders(null);

        App.getSubsonicClientInstance(true);
    }
}
