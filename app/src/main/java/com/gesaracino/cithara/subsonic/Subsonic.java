package com.gesaracino.cithara.subsonic;

import com.gesaracino.cithara.subsonic.api.albumsonglist.AlbumSongListClient;
import com.gesaracino.cithara.subsonic.api.bookmarks.BookmarksClient;
import com.gesaracino.cithara.subsonic.api.browsing.BrowsingClient;
import com.gesaracino.cithara.subsonic.api.internetradio.InternetRadioClient;
import com.gesaracino.cithara.subsonic.api.mediaannotation.MediaAnnotationClient;
import com.gesaracino.cithara.subsonic.api.medialibraryscanning.MediaLibraryScanningClient;
import com.gesaracino.cithara.subsonic.api.mediaretrieval.MediaRetrievalClient;
import com.gesaracino.cithara.subsonic.api.open.OpenClient;
import com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient;
import com.gesaracino.cithara.subsonic.api.podcast.PodcastClient;
import com.gesaracino.cithara.subsonic.api.searching.SearchingClient;
import com.gesaracino.cithara.subsonic.api.sharing.SharingClient;
import com.gesaracino.cithara.subsonic.api.system.SystemClient;
import com.gesaracino.cithara.subsonic.auth.PasswordEncoding;
import com.gesaracino.cithara.subsonic.base.Version;

import java.util.HashMap;
import java.util.Map;

public class Subsonic {
    private static final Version API_MAX_VERSION = Version.of("1.16.1");

    private final Version apiVersion = API_MAX_VERSION;
    private final SubsonicPreferences preferences;

    private SystemClient systemClient;
    private BrowsingClient browsingClient;
    private MediaRetrievalClient mediaRetrievalClient;
    private PlaylistClient playlistClient;
    private SearchingClient searchingClient;
    private AlbumSongListClient albumSongListClient;
    private MediaAnnotationClient mediaAnnotationClient;
    private PodcastClient podcastClient;
    private MediaLibraryScanningClient mediaLibraryScanningClient;
    private BookmarksClient bookmarksClient;
    private InternetRadioClient internetRadioClient;
    private SharingClient sharingClient;
    private OpenClient openClient;

    public Subsonic(SubsonicPreferences preferences) {
        this.preferences = preferences;
    }

    public Version getApiVersion() {
        return apiVersion;
    }

    public SystemClient getSystemClient() {
        if (systemClient == null) {
            systemClient = new SystemClient(this);
        }
        return systemClient;
    }

    public BrowsingClient getBrowsingClient() {
        if (browsingClient == null) {
            browsingClient = new BrowsingClient(this);
        }
        return browsingClient;
    }

    public MediaRetrievalClient getMediaRetrievalClient() {
        if (mediaRetrievalClient == null) {
            mediaRetrievalClient = new MediaRetrievalClient(this);
        }
        return mediaRetrievalClient;
    }

    public PlaylistClient getPlaylistClient() {
        if (playlistClient == null) {
            playlistClient = new PlaylistClient(this);
        }
        return playlistClient;
    }

    public SearchingClient getSearchingClient() {
        if (searchingClient == null) {
            searchingClient = new SearchingClient(this);
        }
        return searchingClient;
    }

    public AlbumSongListClient getAlbumSongListClient() {
        if (albumSongListClient == null) {
            albumSongListClient = new AlbumSongListClient(this);
        }
        return albumSongListClient;
    }

    public MediaAnnotationClient getMediaAnnotationClient() {
        if (mediaAnnotationClient == null) {
            mediaAnnotationClient = new MediaAnnotationClient(this);
        }
        return mediaAnnotationClient;
    }

    // Locked: a pull asks for both podcast lists from two threads at once. Two clients would be two caches on one
    // directory, and one that opens it while the other writes a list can remove that list.
    public synchronized PodcastClient getPodcastClient() {
        if (podcastClient == null) {
            podcastClient = new PodcastClient(this);
        }
        return podcastClient;
    }

    public MediaLibraryScanningClient getMediaLibraryScanningClient() {
        if (mediaLibraryScanningClient == null) {
            mediaLibraryScanningClient = new MediaLibraryScanningClient(this);
        }
        return mediaLibraryScanningClient;
    }

    public BookmarksClient getBookmarksClient() {
        if (bookmarksClient == null) {
            bookmarksClient = new BookmarksClient(this);
        }
        return bookmarksClient;
    }

    public InternetRadioClient getInternetRadioClient() {
        if (internetRadioClient == null) {
            internetRadioClient = new InternetRadioClient(this);
        }
        return internetRadioClient;
    }

    public SharingClient getSharingClient() {
        if (sharingClient == null) {
            sharingClient = new SharingClient(this);
        }
        return sharingClient;
    }

    public OpenClient getOpenClient() {
        if (openClient == null) {
            openClient = new OpenClient(this);
        }
        return openClient;
    }

    public String getUrl() {
        String url = preferences.getServerUrl() + "/rest/";
        // Collapse the slash joined to a trailing slash of the stored address, but never the
        // "//" after the scheme: a host name starting with "rest" would lose one (API-004).
        int schemeEnd = url.indexOf("://");
        int start = schemeEnd < 0 ? 0 : schemeEnd + 3;
        return url.substring(0, start) + url.substring(start).replace("//rest", "/rest");
    }

    /**
     * A new token and salt for one API call in token mode (A20, AUTH-010), or null when there is no
     * password in memory to make one from (Legacy mode, no authentication): the call then keeps the
     * pair of {@link #getParams()}. Used by the cache-key interceptor of this client's Retrofit client.
     */
    public SubsonicPreferences.TokenPair newTokenPair() {
        SubsonicPreferences.SubsonicAuthentication auth = preferences.getAuthentication();
        return auth == null ? null : auth.newPair();
    }

    public Map<String, String> getParams() {
        Map<String, String> params = new HashMap<>();
        params.put("u", preferences.getUsername());

        SubsonicPreferences.SubsonicAuthentication auth = preferences.getAuthentication();
        if (auth != null) {
            // Legacy sign-in: the password goes out as "enc:" + hex, on API calls and in media
            // URLs. Encoded here, where the parameter is made for the wire, and never stored:
            // App.getSubsonicClient() writes auth.getPassword() back to the preferences.
            if (auth.getPassword() != null)
                params.put("p", PasswordEncoding.hex(auth.getPassword()));
            if (auth.getSalt() != null)
                params.put("s", auth.getSalt());
            if (auth.getToken() != null)
                params.put("t", auth.getToken());
        }

        params.put("v", getApiVersion().getVersionString());
        params.put("c", preferences.getClientName());
        params.put("f", "json");

        return params;
    }
}
