package com.gesaracino.cithara.database.dao;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import com.gesaracino.cithara.model.InternetRadioStationCache;

import java.util.List;

/**
 * The cached radio stations, keyed by (server_id, id) since v30.
 *
 * <p>The methods without a {@code serverId} keep their old behaviour: they read and delete across
 * every server (and across the {@code ''} partition of the rows cached before v30), and the entity
 * they write carries whatever {@code serverId} it has, {@code ''} by default. The variants that take
 * a {@code serverId} touch that server's partition only. The stations the user created on the device
 * ({@code source = 'local'}) are stored in the same table.
 */
@Dao
public interface InternetRadioStationDao {
    @Query("SELECT * FROM internet_radio_station_cache")
    List<InternetRadioStationCache> getAll();

    @Query("SELECT * FROM internet_radio_station_cache WHERE server_id = :serverId")
    List<InternetRadioStationCache> getAll(String serverId);

    @Query("SELECT * FROM internet_radio_station_cache WHERE source = 'local'")
    List<InternetRadioStationCache> getLocal();

    @Query("SELECT * FROM internet_radio_station_cache WHERE server_id = :serverId AND source = 'local'")
    List<InternetRadioStationCache> getLocal(String serverId);

    @Query("SELECT * FROM internet_radio_station_cache WHERE id = :id LIMIT 1")
    InternetRadioStationCache getById(String id);

    @Query("SELECT * FROM internet_radio_station_cache WHERE server_id = :serverId AND id = :id")
    InternetRadioStationCache getById(String serverId, String id);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<InternetRadioStationCache> stations);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(InternetRadioStationCache station);

    /** Assigns {@code serverId} to the station, then replaces its row. */
    default void insertFor(String serverId, InternetRadioStationCache station) {
        station.setServerId(serverId);
        insert(station);
    }

    /** Assigns {@code serverId} to every station, then replaces their rows. */
    default void insertAllFor(String serverId, List<InternetRadioStationCache> stations) {
        for (InternetRadioStationCache station : stations) {
            station.setServerId(serverId);
        }
        insertAll(stations);
    }

    @Update
    void update(InternetRadioStationCache station);

    @Query("DELETE FROM internet_radio_station_cache WHERE id = :id")
    void deleteById(String id);

    @Query("DELETE FROM internet_radio_station_cache WHERE server_id = :serverId AND id = :id")
    void deleteById(String serverId, String id);

    @Query("DELETE FROM internet_radio_station_cache WHERE source = 'subsonic'")
    void deleteSubsonic();

    @Query("DELETE FROM internet_radio_station_cache WHERE server_id = :serverId AND source = 'subsonic'")
    void deleteSubsonic(String serverId);

    @Query("DELETE FROM internet_radio_station_cache")
    void deleteAll();

    @Query("DELETE FROM internet_radio_station_cache WHERE server_id = :serverId")
    void deleteAll(String serverId);
}
