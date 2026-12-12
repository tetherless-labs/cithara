package com.gesaracino.cithara.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.os.Bundle;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.List;

/**
 * SYNC-004 (F-14, SUB-ID-001, SUB-QUEUE-002): "now playing", play scrobbles and bookmarks are sent
 * only with ids of the right kind. Songs scrobble with their id; a radio station and a podcast
 * episode are no media file for a scrobble; a podcast bookmark uses the episode's streamId (the id
 * the episode is streamed by); a radio station has no bookmark.
 */
@RunWith(RobolectricTestRunner.class)
public class MediaManagerAnnotationIdsTest {
    private static MediaItem item(String mediaId, String type, String streamId) {
        Bundle extras = new Bundle();
        extras.putString("id", mediaId);
        if (type != null) extras.putString("type", type);
        if (streamId != null) extras.putString("streamId", streamId);
        return new MediaItem.Builder()
                .setMediaId(mediaId)
                .setMediaMetadata(new MediaMetadata.Builder().setExtras(extras).build())
                .build();
    }

    private static MediaItem song() {
        return item("song-1", "music", null);
    }

    private static MediaItem episode() {
        return item("episode-1", "podcast", "stream-1");
    }

    private static MediaItem station() {
        return item("radio-1", "radio", null);
    }

    private static final class Scrobbles {
        final List<String> sent = new ArrayList<>();

        void send(String id, Boolean submission) {
            sent.add(id + ":" + submission);
        }
    }

    // ---- scrobble and "now playing"

    @Test
    public void aSongScrobblesWithItsId() {
        Scrobbles scrobbles = new Scrobbles();

        MediaManager.scrobble(song(), false, scrobbles::send);
        MediaManager.scrobble(song(), true, scrobbles::send);

        assertEquals(List.of("song-1:false", "song-1:true"), scrobbles.sent);
    }

    @Test
    public void aSongWithoutATypeStillScrobbles() {
        Scrobbles scrobbles = new Scrobbles();

        MediaManager.scrobble(item("song-2", null, null), false, scrobbles::send);

        assertEquals(List.of("song-2:false"), scrobbles.sent);
    }

    @Test
    public void aRadioStationIsNeverScrobbledNorAnnouncedAsNowPlaying() {
        Scrobbles scrobbles = new Scrobbles();

        MediaManager.scrobble(station(), false, scrobbles::send);
        MediaManager.scrobble(station(), true, scrobbles::send);

        assertTrue("sent: " + scrobbles.sent, scrobbles.sent.isEmpty());
    }

    @Test
    public void aPodcastEpisodeIsNeverScrobbledNorAnnouncedAsNowPlaying() {
        Scrobbles scrobbles = new Scrobbles();

        MediaManager.scrobble(episode(), false, scrobbles::send);
        MediaManager.scrobble(episode(), true, scrobbles::send);

        assertTrue("sent: " + scrobbles.sent, scrobbles.sent.isEmpty());
    }

    // ---- SYNC-003: a play goes to the submitter, "now playing" goes straight to the server

    @Test
    public void aPlayGoesToThePlaySubmitterAndNowPlayingNeverDoes() {
        List<String> plays = new ArrayList<>();
        List<String> nowPlaying = new ArrayList<>();

        MediaManager.scrobble(song(), true, MediaManager.scrobbleSender(plays::add, nowPlaying::add));
        MediaManager.scrobble(song(), false, MediaManager.scrobbleSender(plays::add, nowPlaying::add));

        assertEquals(List.of("song-1"), plays);
        assertEquals(List.of("song-1"), nowPlaying);
    }

    @Test
    public void aRadioStationOrAPodcastEpisodeReachesNeitherPath() {
        List<String> plays = new ArrayList<>();
        List<String> nowPlaying = new ArrayList<>();

        for (MediaItem item : List.of(station(), episode())) {
            MediaManager.scrobble(item, true, MediaManager.scrobbleSender(plays::add, nowPlaying::add));
            MediaManager.scrobble(item, false, MediaManager.scrobbleSender(plays::add, nowPlaying::add));
        }

        assertTrue("plays: " + plays, plays.isEmpty());
        assertTrue("now playing: " + nowPlaying, nowPlaying.isEmpty());
    }

    @Test
    public void onlySongsAreScrobbleable() {
        assertTrue(MediaManager.isScrobbleable(song()));
        assertTrue(MediaManager.isScrobbleable(item("song-2", null, null)));
        org.junit.Assert.assertFalse(MediaManager.isScrobbleable(station()));
        org.junit.Assert.assertFalse(MediaManager.isScrobbleable(episode()));
        org.junit.Assert.assertFalse(MediaManager.isScrobbleable(null));
    }

    // ---- bookmarks

    @Test
    public void aPodcastBookmarkIsCreatedWithTheStreamId() {
        List<String> sent = new ArrayList<>();

        MediaManager.createServerBookmark(episode(), 90_000L, (id, position) -> sent.add(id + ":" + position));

        assertEquals(List.of("stream-1:90000"), sent);
    }

    @Test
    public void aPodcastBookmarkIsDeletedWithTheStreamId() {
        List<String> sent = new ArrayList<>();

        MediaManager.deleteServerBookmark(episode(), sent::add);

        assertEquals(List.of("stream-1"), sent);
    }

    @Test
    public void anEpisodeWithoutAStreamIdKeepsItsOwnIdForTheBookmark() {
        // A queue restored from the saved session carries no streamId: on every supported server the
        // episode id and its streamId are the same value, so the bookmark still goes to the right item.
        List<String> sent = new ArrayList<>();

        MediaManager.createServerBookmark(item("episode-2", "podcast", null), 90_000L, (id, position) -> sent.add(id));
        MediaManager.createServerBookmark(item("episode-3", "podcast", ""), 90_000L, (id, position) -> sent.add(id));

        assertEquals(List.of("episode-2", "episode-3"), sent);
    }

    @Test
    public void aSongBookmarkKeepsItsId() {
        List<String> created = new ArrayList<>();
        List<String> deleted = new ArrayList<>();

        // A song's streamId extra, if there were one, is not used: songs are addressed by id.
        MediaItem longSong = item("song-3", "music", "other");
        MediaManager.createServerBookmark(longSong, 90_000L, (id, position) -> created.add(id + ":" + position));
        MediaManager.deleteServerBookmark(longSong, deleted::add);

        assertEquals(List.of("song-3:90000"), created);
        assertEquals(List.of("song-3"), deleted);
    }

    @Test
    public void aRadioStationHasNoBookmark() {
        List<String> sent = new ArrayList<>();

        MediaManager.createServerBookmark(station(), 90_000L, (id, position) -> sent.add(id));
        MediaManager.deleteServerBookmark(station(), sent::add);

        assertTrue("sent: " + sent, sent.isEmpty());
    }
}
