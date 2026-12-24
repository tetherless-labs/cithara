package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.model.Server;
import com.gesaracino.cithara.repository.ServerRepository;

import java.util.List;

public class LoginViewModel extends AndroidViewModel {
    private final ServerRepository serverRepository;

    private Server toEdit = null;

    private final MutableLiveData<Boolean> loginSucceeded = new MutableLiveData<>(false);

    private final MutableLiveData<String> signInRequest = new MutableLiveData<>();

    public LoginViewModel(@NonNull Application application) {
        super(application);

        serverRepository = new ServerRepository();
    }

    public LiveData<List<Server>> getServerList() {
        return serverRepository.getLiveServer();
    }

    public void deleteServer(Server server) {
        if (server != null) {
            serverRepository.delete(server);
        } else if (toEdit != null) {
            serverRepository.delete(toEdit);
        }
    }

    public void setServerToEdit(Server server) {
        toEdit = server;
    }

    public Server getServerToEdit() {
        return toEdit;
    }

    /** The id of a saved server the list is asked to sign in to, or null. */
    public LiveData<String> getSignInRequest() {
        return signInRequest;
    }

    public void requestSignIn(@androidx.annotation.Nullable String serverId) {
        signInRequest.setValue(serverId);
    }

    public LiveData<Boolean> getLoginSucceeded() {
        return loginSucceeded;
    }

    public void setLoginSucceeded(boolean succeeded) {
        loginSucceeded.setValue(succeeded);
    }
}
