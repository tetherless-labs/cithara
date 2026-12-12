package com.gesaracino.cithara.repository;

import androidx.lifecycle.LiveData;

import com.gesaracino.cithara.database.AppDatabase;
import com.gesaracino.cithara.database.dao.LyricsDao;
import com.gesaracino.cithara.model.LyricsCache;

/** The lyrics cache is keyed by server: every method takes the server id the caller captured. */
public class LyricsRepository {
    private final LyricsDao lyricsDao = AppDatabase.getInstance().lyricsDao();

    public LyricsCache getLyrics(String serverId, String songId) {
        GetLyricsThreadSafe getLyricsThreadSafe = new GetLyricsThreadSafe(lyricsDao, serverId, songId);
        Thread thread = new Thread(getLyricsThreadSafe);
        thread.start();

        try {
            thread.join();
            return getLyricsThreadSafe.getLyrics();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }

        return null;
    }

    public LiveData<LyricsCache> observeLyrics(String serverId, String songId) {
        return lyricsDao.observeOne(serverId, songId);
    }

    /** Saves under the server id the row carries. */
    public void insert(LyricsCache lyricsCache) {
        InsertThreadSafe insert = new InsertThreadSafe(lyricsDao, lyricsCache);
        Thread thread = new Thread(insert);
        thread.start();
    }

    public void delete(String serverId, String songId) {
        DeleteThreadSafe delete = new DeleteThreadSafe(lyricsDao, serverId, songId);
        Thread thread = new Thread(delete);
        thread.start();
    }

    private static class GetLyricsThreadSafe implements Runnable {
        private final LyricsDao lyricsDao;
        private final String serverId;
        private final String songId;
        private LyricsCache lyricsCache;

        public GetLyricsThreadSafe(LyricsDao lyricsDao, String serverId, String songId) {
            this.lyricsDao = lyricsDao;
            this.serverId = serverId;
            this.songId = songId;
        }

        @Override
        public void run() {
            lyricsCache = lyricsDao.getOne(serverId, songId);
        }

        public LyricsCache getLyrics() {
            return lyricsCache;
        }
    }

    private static class InsertThreadSafe implements Runnable {
        private final LyricsDao lyricsDao;
        private final LyricsCache lyricsCache;

        public InsertThreadSafe(LyricsDao lyricsDao, LyricsCache lyricsCache) {
            this.lyricsDao = lyricsDao;
            this.lyricsCache = lyricsCache;
        }

        @Override
        public void run() {
            lyricsDao.insert(lyricsCache);
        }
    }

    private static class DeleteThreadSafe implements Runnable {
        private final LyricsDao lyricsDao;
        private final String serverId;
        private final String songId;

        public DeleteThreadSafe(LyricsDao lyricsDao, String serverId, String songId) {
            this.lyricsDao = lyricsDao;
            this.serverId = serverId;
            this.songId = songId;
        }

        @Override
        public void run() {
            lyricsDao.delete(serverId, songId);
        }
    }
}
