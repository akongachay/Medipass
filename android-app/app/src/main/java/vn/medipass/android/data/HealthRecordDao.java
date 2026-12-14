package vn.medipass.android.data;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface HealthRecordDao {
    @Query("SELECT * FROM health_records WHERE owner = :owner ORDER BY createdAt DESC")
    List<HealthRecordEntity> list(String owner);

    @Query("SELECT COUNT(*) FROM health_records WHERE owner = ''")
    int countUnassigned();

    @Query("UPDATE health_records SET owner = :owner WHERE owner = ''")
    int assignUnassignedToOwner(String owner);

    @Query("SELECT * FROM health_records WHERE id = :id AND owner = :owner LIMIT 1")
    HealthRecordEntity findById(String id, String owner);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(HealthRecordEntity record);

    @Query("UPDATE health_records SET serverDocumentId = :serverDocumentId WHERE id = :id AND owner = :owner")
    void markUploaded(String id, String owner, String serverDocumentId);
}
