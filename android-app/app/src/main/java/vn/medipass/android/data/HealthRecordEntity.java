package vn.medipass.android.data;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.ColumnInfo;
import androidx.room.PrimaryKey;

@Entity(tableName = "health_records")
public class HealthRecordEntity {
    @PrimaryKey
    @NonNull
    public String id;
    @NonNull
    public String title;
    @NonNull
    public String type;
    @ColumnInfo(defaultValue = "")
    @NonNull
    public String owner;
    public long createdAt;
    public String encryptedFilePath;
    public String serverDocumentId;
    public String visitDate;
    public String facilityName;
    public String diagnosis;

    public HealthRecordEntity(@NonNull String id, @NonNull String title, @NonNull String type,
                              @NonNull String owner, long createdAt, String encryptedFilePath, String serverDocumentId,
                              String visitDate, String facilityName, String diagnosis) {
        this.id = id;
        this.title = title;
        this.type = type;
        this.owner = owner;
        this.createdAt = createdAt;
        this.encryptedFilePath = encryptedFilePath;
        this.serverDocumentId = serverDocumentId;
        this.visitDate = visitDate;
        this.facilityName = facilityName;
        this.diagnosis = diagnosis;
    }
}
