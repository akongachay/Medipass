package vn.medipass;

import jakarta.persistence.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

@Entity @Table(name="health_records")
class HealthRecord {
    @Id String id;
    @Column(nullable=false) String owner;
    @Column(nullable=false) String encryptedPayload;
    @Column(nullable=false) Instant createdAt;
    @Version long version;
    protected HealthRecord() {}
    HealthRecord(String id,String owner,String payload,Instant at){this.id=id;this.owner=owner;this.encryptedPayload=payload;this.createdAt=at;}
}
interface HealthRecordRepository extends JpaRepository<HealthRecord,String> { List<HealthRecord> findByOwnerOrderByCreatedAtDesc(String owner); }

@Entity @Table(name="share_sessions")
class ShareSession {
    @Id String id;
    @Column(nullable=false) String owner;
    String doctor;
    @Column(nullable=false) String tokenHash;
    @Column(nullable=false) String encryptedScope;
    @Column(nullable=false) Instant expiresAt;
    @Column(nullable=false) Instant qrExpiresAt;
    @Column(nullable=false) boolean consumed;
    @Column(nullable=false) boolean requested;
    @Column(nullable=false) boolean approved;
    @Column(nullable=false) boolean revoked;
    Boolean allowDoctorNotes;
    @Column(nullable=false) Instant createdAt;
    @Version long version;
    protected ShareSession() {}
}
interface ShareSessionRepository extends JpaRepository<ShareSession,String> {
    Optional<ShareSession> findFirstByTokenHash(String tokenHash);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select s from ShareSession s where s.tokenHash=:hash") Optional<ShareSession> lockByTokenHash(@Param("hash") String hash);
    List<ShareSession> findByOwnerOrderByCreatedAtDesc(String owner);
    List<ShareSession> findByDoctorOrderByCreatedAtDesc(String doctor);
    List<ShareSession> findByOwner(String owner);
    List<ShareSession> findByDoctor(String doctor);
}

@Entity @Table(name="patient_profiles")
class PatientProfile {
    @Id String owner;
    @Lob @Column(nullable=false) String encryptedPayload;
    @Column(nullable=false) Instant updatedAt;
    protected PatientProfile() {}
    PatientProfile(String owner, String encryptedPayload, Instant updatedAt) {
        this.owner=owner; this.encryptedPayload=encryptedPayload; this.updatedAt=updatedAt;
    }
}
interface PatientProfileRepository extends JpaRepository<PatientProfile,String> {}

@Entity @Table(name="health_documents")
class HealthDocument {
    @Id String id;
    @Column(nullable=false) String owner;
    @Column(nullable=false, length=160) String title;
    @Column(nullable=false, length=40) String type;
    @Column(nullable=false, length=40) String contentType;
    @Column(nullable=false, length=120) String fileName;
    @Column(length=40) String visitDate;
    @Column(length=160) String facilityName;
    @Column(length=2000) String diagnosis;
    @Lob @Column(nullable=false) String encryptedContent;
    @Column(nullable=false) Instant createdAt;
    protected HealthDocument() {}
    HealthDocument(String id, String owner, String title, String type, String contentType,
                   String fileName, String visitDate, String facilityName, String diagnosis,
                   String encryptedContent, Instant createdAt) {
        this.id=id; this.owner=owner; this.title=title; this.type=type;
        this.contentType=contentType; this.fileName=fileName;
        this.visitDate=visitDate; this.facilityName=facilityName; this.diagnosis=diagnosis;
        this.encryptedContent=encryptedContent; this.createdAt=createdAt;
    }
}
interface HealthDocumentRepository extends JpaRepository<HealthDocument,String> {
    List<HealthDocument> findByOwnerOrderByCreatedAtDesc(String owner);
    @Query("select document from HealthDocument document where document.owner = :owner order by document.createdAt desc")
    Stream<HealthDocument> streamByOwner(@Param("owner") String owner);
    Optional<HealthDocument> findByIdAndOwner(String id, String owner);
}

@Entity @Table(name="health_reminders")
class HealthReminder {
    @Id String id;
    @Column(nullable=false) String owner;
    @Lob @Column(nullable=false) String encryptedPayload;
    @Column(nullable=false) Instant dueAt;
    @Column(nullable=false) boolean repeatDaily;
    @Column(nullable=false) Instant createdAt;
    protected HealthReminder() {}
    HealthReminder(String id, String owner, String encryptedPayload, Instant dueAt,
                   boolean repeatDaily, Instant createdAt) {
        this.id=id; this.owner=owner; this.encryptedPayload=encryptedPayload;
        this.dueAt=dueAt; this.repeatDaily=repeatDaily;
        this.createdAt=createdAt;
    }
}
interface HealthReminderRepository extends JpaRepository<HealthReminder,String> {
    List<HealthReminder> findByOwnerOrderByDueAtAsc(String owner);
    Optional<HealthReminder> findByIdAndOwner(String id, String owner);
}

@Entity @Table(name="doctor_contributions")
class DoctorContribution {
    @Id String id;
    @Column(nullable=false) String owner;
    @Column(nullable=false) String doctor;
    @Column(nullable=false) String shareId;
    @Column(nullable=false, length=20) String status;
    @Lob @Column(nullable=false) String encryptedPayload;
    @Column(nullable=false) Instant createdAt;
    Instant reviewedAt;
    protected DoctorContribution() {}
    DoctorContribution(String id, String owner, String doctor, String shareId,
                       String status, String encryptedPayload, Instant createdAt) {
        this.id=id; this.owner=owner; this.doctor=doctor; this.shareId=shareId;
        this.status=status; this.encryptedPayload=encryptedPayload; this.createdAt=createdAt;
    }
}
interface DoctorContributionRepository extends JpaRepository<DoctorContribution,String> {
    List<DoctorContribution> findByOwnerOrderByCreatedAtDesc(String owner);
    List<DoctorContribution> findByDoctor(String doctor);
}

@Entity @Table(name="audit_events")
class AuditEvent {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long sequence;
    @Column(nullable=false) Instant at;
    @Column(nullable=false) String actor;
    @Column(nullable=false) String subjectOwner;
    @Column(nullable=false) String action;
    @Column(nullable=false) String resource;
    String device;
    @Column(nullable=false) String previousMac;
    @Column(nullable=false) String mac;
    protected AuditEvent() {}
    AuditEvent(Instant at,String actor,String subjectOwner,String action,String resource,String device,String previousMac,String mac){this.at=at;this.actor=actor;this.subjectOwner=subjectOwner;this.action=action;this.resource=resource;this.device=device;this.previousMac=previousMac;this.mac=mac;}
}
interface AuditEventRepository extends JpaRepository<AuditEvent,Long> {
    List<AuditEvent> findAllByOrderBySequenceAsc();
    List<AuditEvent> findBySubjectOwnerOrderBySequenceAsc(String subjectOwner);
    List<AuditEvent> findByActorOrSubjectOwner(String actor, String subjectOwner);
}

@Entity @Table(name="security_alerts")
class SecurityAlert {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(nullable=false, length=40) String category;
    @Column(nullable=false, length=20) String severity;
    @Column(nullable=false, length=160) String source;
    @Column(nullable=false, length=500) String description;
    @Column(nullable=false) Instant createdAt;
    @Column(nullable=false) Instant lastSeenAt;
    @Column(nullable=false) int occurrences;
    @Column(nullable=false) boolean acknowledged;
    protected SecurityAlert() {}
}
interface SecurityAlertRepository extends JpaRepository<SecurityAlert,Long> {
    List<SecurityAlert> findTop100ByOrderByLastSeenAtDesc();
    List<SecurityAlert> findBySource(String source);
    Optional<SecurityAlert> findFirstByCategoryAndSourceAndAcknowledgedFalseAndLastSeenAtAfterOrderByLastSeenAtDesc(
        String category, String source, Instant after);
}

@Entity @Table(name="consent_records")
class ConsentRecord {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(nullable=false, length=254) String owner;
    @Column(nullable=false, length=40) String policyVersion;
    @Column(nullable=false, length=64) String policyHash;
    @Lob @Column(nullable=false) String policyText;
    @Lob @Column(nullable=false) String scopes;
    @Column(nullable=false, length=20) String action;
    @Column(nullable=false) Instant recordedAt;
    protected ConsentRecord() {}
    ConsentRecord(String owner, String policyVersion, String policyHash, String policyText,
                  String scopes, String action, Instant recordedAt) {
        this.owner=owner; this.policyVersion=policyVersion; this.policyHash=policyHash;
        this.policyText=policyText; this.scopes=scopes; this.action=action; this.recordedAt=recordedAt;
    }
}
interface ConsentRecordRepository extends JpaRepository<ConsentRecord,Long> {
    List<ConsentRecord> findByOwnerOrderByRecordedAtAsc(String owner);
}

@Entity @Table(name="trusted_devices")
class TrustedDevice {
    @Id String id;
    @Column(nullable=false, length=254) String owner;
    @Column(nullable=false, length=180) String label;
    @Lob @Column(nullable=false) String publicKey;
    @Lob String encryptedFcmToken;
    @Column(nullable=false) Instant createdAt;
    @Column(nullable=false) Instant lastSeenAt;
    @Column(nullable=false) boolean active;
    protected TrustedDevice() {}
}
interface TrustedDeviceRepository extends JpaRepository<TrustedDevice,String> {
    Optional<TrustedDevice> findByOwnerAndId(String owner, String id);
    List<TrustedDevice> findByOwnerAndActiveTrue(String owner);
    boolean existsByOwnerAndId(String owner, String id);
    long countByOwnerAndActiveTrue(String owner);
    void deleteByOwner(String owner);
}
