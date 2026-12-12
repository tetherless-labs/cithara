package com.gesaracino.cithara.repository;

import androidx.lifecycle.LiveData;

import com.gesaracino.cithara.database.AppDatabase;
import com.gesaracino.cithara.database.dao.ChronologyDao;
import com.gesaracino.cithara.model.Chronology;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ChronologyRepository {
    /**
     * Saves run one after the other, in call order, on one thread shared by the app (as the queue and
     * download writes do), instead of a new thread per play.
     */
    private static final ExecutorService SAVE_EXECUTOR = Executors.newSingleThreadExecutor();

    private final ChronologyDao chronologyDao = AppDatabase.getInstance().chronologyDao();

    /** The songs played on the server since the time, most played first (see {@link ChronologyDao#getTopSince}). */
    public LiveData<List<Chronology>> getChronology(String server, long since) {
        return chronologyDao.getTopSince(server, since);
    }

    /** Saves one play (the song's row and one play row, in one transaction) off the calling thread. */
    public void insert(Chronology item) {
        SAVE_EXECUTOR.execute(() -> chronologyDao.savePlay(item));
    }
}
