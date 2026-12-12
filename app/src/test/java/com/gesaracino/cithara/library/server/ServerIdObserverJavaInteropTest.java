package com.gesaracino.cithara.library.server;

import static org.junit.Assert.assertEquals;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;

import com.gesaracino.cithara.testutil.FakeSharedPreferences;
import com.gesaracino.cithara.testutil.MainDispatcherRule;

import org.junit.Rule;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Proves that a Java caller can consume the Kotlin StateFlow-backed {@link ServerIdObserver}
 * through {@link LiveData} and {@code current()}, with no {@code suspend} or {@code Flow} needed.
 */
public class ServerIdObserverJavaInteropTest {

    @Rule
    public InstantTaskExecutorRule instantTaskExecutorRule = new InstantTaskExecutorRule();

    @Rule
    public MainDispatcherRule mainDispatcherRule = new MainDispatcherRule();

    @Test
    public void javaCallerReceivesServerIdChangesThroughLiveData() {
        FakeSharedPreferences prefs = new FakeSharedPreferences();
        ServerIdObserver serverIdObserver = new ServerIdObserver(prefs);

        List<String> received = new ArrayList<>();
        Observer<String> observer = received::add;
        LiveData<String> liveData = serverIdObserver.asLiveData();
        liveData.observeForever(observer);
        try {
            prefs.edit().putString("server_id", "server-1").apply();
            prefs.edit().putString("server_id", "server-2").apply();
            prefs.edit().putString("unrelated", "x").apply();
            prefs.edit().remove("server_id").apply();

            assertEquals(Arrays.asList(null, "server-1", "server-2", null), received);
            assertEquals(null, serverIdObserver.current());
        } finally {
            liveData.removeObserver(observer);
            serverIdObserver.close();
        }
    }
}
