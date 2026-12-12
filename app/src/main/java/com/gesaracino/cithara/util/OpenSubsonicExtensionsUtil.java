package com.gesaracino.cithara.util;

import androidx.annotation.VisibleForTesting;

import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.subsonic.profile.ServerProfile;
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore;

import java.util.List;

/**
 * Asks whether the active server supports an OpenSubsonic extension, from the active server's
 * {@link ServerProfile} (filled by {@code ServerProfileRefresher} on every server change). It does
 * not read the global {@code open_subsonic} and {@code open_subsonic_extensions} preferences.
 *
 * <ul>
 *   <li>The answer is true only when the profile lists the extension with the asked version. The
 *   profile holds the versions the server supports, so v1 asked of a server that lists only v2 is
 *   false. An extension listed without versions is not supported at any version.</li>
 *   <li>No active server, no profile for it, a profile that was never filled, a failed refresh
 *   (the refresher stores "no extensions" then) or a profile that cannot be read: false. Nothing
 *   here throws. Before the first refresh of a server this session (it starts about a second after
 *   the server becomes active) the answer comes from the profile stored by an earlier run, or is
 *   false for a server never refreshed.</li>
 *   <li>The extension name is matched exactly. A blank or null name is never supported.</li>
 * </ul>
 */
public class OpenSubsonicExtensionsUtil {
    /** The version of each extension this app uses. */
    private static final int USED_VERSION = 1;

    public static boolean isTranscodeOffsetExtensionAvailable() {
        return supports("transcodeOffset", USED_VERSION);
    }

    public static boolean isFormPostExtensionAvailable() {
        return supports("formPost", USED_VERSION);
    }

    public static boolean isSongLyricsExtensionAvailable() {
        return supports("songLyrics", USED_VERSION);
    }

    /** True when the active server supports version {@code version} of the extension {@code name}. */
    public static boolean supports(String name, int version) {
        try {
            return supports(new ServerProfileStore(), ActiveServer.current(), name, version);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The same check for an explicit server id and store, so a test does not depend on the app's active server. */
    @VisibleForTesting
    static boolean supports(ServerProfileStore store, String serverId, String name, int version) {
        if (serverId == null) return false;
        try {
            return supports(store.get(serverId), name, version);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The same check for an explicit profile (a null profile supports nothing). */
    @VisibleForTesting
    static boolean supports(ServerProfile profile, String name, int version) {
        if (profile == null || name == null || name.trim().isEmpty()) return false;
        List<Integer> versions = profile.getExtensions().get(name);
        return versions != null && versions.contains(version);
    }
}
