package com.gesaracino.cithara.service;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.InstrumentationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.util.Log;

import dalvik.system.PathClassLoader;

/**
 * Test-only (CarErrorTextControllerRetryTest): runs in the {@code :remote} process of the TEST package and hosts a
 * public Media3 controller of the session whose token it is sent, as a controller of another process does.
 *
 * The test package's own code has no Media3 and no Kotlin runtime (the instrumented app provides them, and the test APK
 * leaves out what the app already has), so this shim is plain Java and the logic, {@link RemoteControllerCore}, is loaded
 * through a class loader over the test APK and the app APK. Both paths are derived here, from the installed packages (this
 * package's own code path; the target package of this package's {@code <instrumentation>} declaration), never from the
 * binding intent. The service is exported (a test-only component, declared in the test manifest) and any process can bind
 * to it, so every message is checked: only a sender signed with the same key as this test package (the instrumented app,
 * whose process runs the test) is served; messages of any other sender are dropped. The constants are inlined by the
 * compiler on both sides.
 */
public class RemoteControllerService extends Service {
    public static final int MSG_CONNECT = 1;
    public static final int MSG_EVENT = 2;
    public static final int MSG_RELEASE = 3;
    public static final String KEY_TOKEN = "token";
    public static final String KEY_EVENT = "event";

    private static final String TAG = "RemoteControllerService";

    private Messenger messenger;
    private Handler.Callback core;
    private boolean untrustedLogged;

    @Override
    public IBinder onBind(Intent intent) {
        if (messenger == null) {
            try {
                ClassLoader loader = new PathClassLoader(trustedDexPath(), getClassLoader().getParent());
                core = (Handler.Callback) loader.loadClass("com.gesaracino.cithara.service.RemoteControllerCore")
                        .getConstructor(Context.class).newInstance(this);
                messenger = new Messenger(new Handler(Looper.getMainLooper(), this::handleIfTrusted));
            } catch (ReflectiveOperationException | PackageManager.NameNotFoundException e) {
                throw new IllegalStateException("cannot load the remote controller", e);
            }
        }
        return messenger.getBinder();
    }

    /** Serves a message only when its sender is signed with the key of this package; {@code sendingUid} is set by the system. */
    private boolean handleIfTrusted(Message msg) {
        if (getPackageManager().checkSignatures(msg.sendingUid, Process.myUid()) == PackageManager.SIGNATURE_MATCH) {
            return core.handleMessage(msg);
        }
        if (!untrustedLogged) {
            untrustedLogged = true;
            Log.w(TAG, "dropping a message of uid " + msg.sendingUid + ": not signed with the key of " + getPackageName());
        }
        return true;
    }

    /** This test APK, then the APK of the app it instruments (where Media3 and the Kotlin runtime are); no caller input. */
    @SuppressWarnings("deprecation")
    private String trustedDexPath() throws PackageManager.NameNotFoundException {
        PackageManager packageManager = getPackageManager();
        InstrumentationInfo[] instrumentations = packageManager.getPackageInfo(getPackageName(), PackageManager.GET_INSTRUMENTATION).instrumentation;
        if (instrumentations == null || instrumentations.length == 0) {
            throw new IllegalStateException("no instrumentation declared by " + getPackageName());
        }
        String target = instrumentations[0].targetPackage;
        return getPackageCodePath() + ":" + packageManager.getApplicationInfo(target, 0).sourceDir;
    }
}
