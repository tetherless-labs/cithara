package com.gesaracino.cithara.database.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import com.gesaracino.cithara.model.Server;

import java.util.List;

@Dao
public interface ServerDao {
    @Query("SELECT * FROM server")
    LiveData<List<Server>> getAll();

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(Server server);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertNew(Server server);

    @Query("SELECT * FROM server WHERE id = :id")
    Server getById(String id);

    @Query("SELECT * FROM server")
    List<Server> getAllSync();

    @Update
    void update(Server server);

    @Query("UPDATE server SET low_security = 1 WHERE id = :id")
    void enablePasswordMethod(String id);

    @Delete
    void delete(Server server);
}