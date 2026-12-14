package vn.medipass.android.data;

import androidx.room.Database;
import androidx.room.RoomDatabase;

@Database(entities = {HealthRecordEntity.class}, version = 4, exportSchema = false)
public abstract class MediPassDatabase extends RoomDatabase {
    public abstract HealthRecordDao healthRecordDao();
}
