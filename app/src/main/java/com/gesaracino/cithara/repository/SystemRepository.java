package com.gesaracino.cithara.repository;

import androidx.annotation.NonNull;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.core.network.PingSignInState;
import com.gesaracino.cithara.core.network.ProbeProfile;
import com.gesaracino.cithara.interfaces.SystemCallback;
import com.gesaracino.cithara.subsonic.Subsonic;
import com.gesaracino.cithara.subsonic.SubsonicPreferences;
import com.gesaracino.cithara.subsonic.auth.PasswordConsentListener;
import com.gesaracino.cithara.subsonic.auth.RetrofitSignInTransport;
import com.gesaracino.cithara.subsonic.auth.SentCredentials;
import com.gesaracino.cithara.subsonic.auth.SignInAnswer;
import com.gesaracino.cithara.subsonic.auth.SignInClients;
import com.gesaracino.cithara.subsonic.auth.SignInMethod;
import com.gesaracino.cithara.subsonic.auth.SignInNegotiator;
import com.gesaracino.cithara.subsonic.auth.SignInResult;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome;
import com.gesaracino.cithara.util.Preferences;

import java.util.function.Consumer;
import java.util.function.Predicate;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class SystemRepository {
    private final Predicate<String> secureAddress;
    private final Consumer<String> rememberPasswordMethod;

    public SystemRepository() {
        this(SignInNegotiator::isSecure, serverId -> new ServerRepository().rememberPasswordMethod(serverId));
    }

    // The two parameters let a test decide what counts as a secure address (a mock server has no
    // TLS) and see the server that is saved as using the password method, without the database.
    public SystemRepository(Predicate<String> secureAddress, Consumer<String> rememberPasswordMethod) {
        this.secureAddress = secureAddress;
        this.rememberPasswordMethod = rememberPasswordMethod;
    }

    /**
     * Signs in to the server the preferences describe, with the method saved for it (token, or password
     * when it is saved as Legacy). When the server refuses the token method (error 41 or 42) the
     * password method is tried: at once over HTTPS, and the method that worked is saved (the
     * preferences and the server row); over plain HTTP the password is not sent, and a callback that
     * is a {@link PasswordConsentListener} is asked, any other one gets the refusal as an error.
     */
    public void checkUserCredential(SystemCallback callback) {
        signIn(false, callback);
    }

    /**
     * The same sign-in once the user agreed to send the password over plain HTTP: the password method
     * only, one ping, and it is saved when the server accepts it.
     */
    public void checkUserCredentialWithPassword(SystemCallback callback) {
        signIn(true, callback);
    }

    /**
     * Pings a server that is not signed in, for its status, with the method saved for it ({@code saved}).
     * The negotiation is the same, but nothing is saved: no preference and no server row. {@code address}
     * is the address {@code clients} point at. The result reaches the callback as a sign-in does.
     */
    public void checkUserCredential(SignInClients clients, String address, SignInMethod saved, SystemCallback callback) {
        negotiate(clients, address, saved, saved, false, callback);
    }

    private void signIn(boolean withPassword, SystemCallback callback) {
        SignInMethod saved = SignInMethod.of(Preferences.isLowScurity());
        Subsonic current = App.getSubsonicClientInstance(false);
        // The client of the saved method is the one the app already has, so the way it signs in is unchanged.
        SignInClients clients = method -> method == saved ? current : clientFor(method);
        negotiate(clients, Preferences.getServer(), saved,
                withPassword ? SignInMethod.PASSWORD : saved, true, callback);
    }

    // A client for the signed-in server that signs in with {@code method}, built from the preferences.
    private static Subsonic clientFor(SignInMethod method) {
        SubsonicPreferences preferences = new SubsonicPreferences();
        preferences.setServerUrl(Preferences.getServer());
        preferences.setUsername(Preferences.getUser());
        // No token and no salt: they would take the place of the password (SubsonicPreferences).
        preferences.setAuthentication(Preferences.getPassword(), null, null, method == SignInMethod.PASSWORD);
        return new Subsonic(preferences);
    }

    private void negotiate(SignInClients clients, String address, SignInMethod saved, SignInMethod startWith,
                           boolean persist, SystemCallback callback) {
        new SignInNegotiator(new RetrofitSignInTransport(clients))
                .negotiate(saved, secureAddress.test(address), startWith, result -> deliver(result, persist, callback));
    }

    private void deliver(SignInResult result, boolean persist, SystemCallback callback) {
        if (result instanceof SignInResult.Success) {
            SignInResult.Success success = (SignInResult.Success) result;
            // Before the callback: what it starts next must already use the method that worked.
            if (persist && success.getChanged() && success.getMethod() == SignInMethod.PASSWORD) {
                savePasswordMethod();
            }
            SignInAnswer.Accepted accepted = success.getAccepted();
            SentCredentials sent = accepted.getSent();
            callback.onSuccess(sent.getPassword(), sent.getToken(), sent.getSalt(),
                    accepted.getServerType(), accepted.getServerVersion());
        } else if (result instanceof SignInResult.NeedsPasswordConsent) {
            Exception refusal = ((SignInResult.NeedsPasswordConsent) result).getRefusal();
            if (callback instanceof PasswordConsentListener) {
                ((PasswordConsentListener) callback).onPasswordConsentNeeded(refusal);
            } else {
                callback.onError(refusal);
            }
        } else if (result instanceof SignInResult.Failure) {
            SignInResult.Failure failure = (SignInResult.Failure) result;
            if (failure.getOutcome() instanceof ApiOutcome.Network) {
                callback.onNetworkFailure(failure.getError());
            } else {
                callback.onError(failure.getError());
            }
        }
    }

    // The signed-in server needs the password method: the preferences say so, the client is rebuilt
    // with the password (and without the token that was made for the refused attempt), and the server
    // row keeps it for the next sign-in.
    private void savePasswordMethod() {
        Preferences.setLowSecurity(true);
        Preferences.setToken(null);
        Preferences.setSalt(null);
        App.getSubsonicClientInstance(true);
        String serverId = Preferences.getServerId();
        if (serverId != null) rememberPasswordMethod.accept(serverId);
    }

    public MutableLiveData<SubsonicResponse> ping() {
        MutableLiveData<SubsonicResponse> pingResult = new MutableLiveData<>();

        App.getSubsonicClientInstance(false)
                .getSystemClient()
                .ping(ProbeProfile.BACKGROUND)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null) {
                            SubsonicResponse answer = response.body().getSubsonicResponse();
                            // The sign-in flag follows the answer (40, 41, 42 or 44 sets it, ok clears it).
                            PingSignInState.record(answer, call.request().url());
                            pingResult.postValue(answer);
                        } else {
                            pingResult.postValue(null);
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        pingResult.postValue(null);
                    }
                });

        return pingResult;
    }
}
