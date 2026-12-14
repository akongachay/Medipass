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

@Entity
@Table(name = "health_records")
class HealthRecord {
    @Id
    String id;
    @Column(nullable = false)
    String owner;
    @Column(nullable = false, length = 16384)
    String encryptedPayload;
    @Column(nullable = false)
    Instant createdAt;
    @Version
    long version;

    protected HealthRecord() {
    }

    HealthRecord(String id, String owner, String payload, Instant at) {
        this.id = id;
        this.owner = owner;
        this.encryptedPayload = payload;
        this.createdAt = at;
    }
}

interface HealthRecordRepository extends JpaRepository<HealthRecord, String> {
    List<HealthRecord> findByOwnerOrderByCreatedAtDesc(String owner);
}

enum ShareStatus {
    AWAITING_SCAN,
    PENDING_APPROVAL,
    ACTIVE,
    DENIED,
    REVOKED,
    EXPIRED
}

@Entity
@Table(name = "share_sessions")
class ShareSession {
    @Id
    String id;
    @Column(nullable = false)
    String owner;
    String doctor;
    @Column(nullable = false)
    String tokenHash;
    @Column(nullable = false)
    String encryptedScope;
    @Lob
    String encryptedFilter;
    @Column(nullable = false)
    Instant expiresAt;
    @Column(nullable = false)
    Instant qrExpiresAt;
    Instant scannedAt;
    Instant approvalExpiresAt;
    Instant approvedAt;
    Instant deniedAt;
    Instant revokedAt;
    @Column(length = 500)
    String decisionReason;
    @Column(length = 16)
    String verificationCode;
    Integer durationMinutes;
    Integer qrTtlMinutes;
    Integer maxViews;
    int viewCount;
    int accessedItemCount;
    Instant lastAccessedAt;
    Integer extensionRequestedMinutes;
    Instant extensionRequestedAt;
    @Enumerated(EnumType.STRING)
    @Column(length = 24)
    ShareStatus status;
    @Column(nullable = false)
    boolean consumed;
    @Column(nullable = false)
    boolean requested;
    @Column(nullable = false)
    boolean approved;
    @Column(nullable = false)
    boolean revoked;
    Boolean allowDoctorNotes;
    @Column(nullable = false)
    Instant createdAt;
    @Version
    long version;

    protected ShareSession() {
    }

    /**
     * Resolves the current lifecycle status, reconciling legacy boolean flags and
     * time/view limits.
     */
    ShareStatus effectiveStatus(Instant now) {
        if (revoked || status == ShareStatus.REVOKED) {
            return ShareStatus.REVOKED;
        }
        if (status == ShareStatus.DENIED) {
            return ShareStatus.DENIED;
        }
        if (status == ShareStatus.EXPIRED) {
            return ShareStatus.EXPIRED;
        }
        if (approved || status == ShareStatus.ACTIVE) {
            if (expiresAt != null && !expiresAt.isAfter(now)) {
                return ShareStatus.EXPIRED;
            }
            if (maxViews != null && viewCount >= maxViews) {
                return ShareStatus.EXPIRED;
            }
            return ShareStatus.ACTIVE;
        }
        if (requested || status == ShareStatus.PENDING_APPROVAL) {
            if (approvalExpiresAt != null && !approvalExpiresAt.isAfter(now)) {
                return ShareStatus.EXPIRED;
            }
            if (approvalExpiresAt == null && expiresAt != null && !expiresAt.isAfter(now)) {
                return ShareStatus.EXPIRED;
            }
            return ShareStatus.PENDING_APPROVAL;
        }
        if (qrExpiresAt != null && !qrExpiresAt.isAfter(now)) {
            return ShareStatus.EXPIRED;
        }
        return ShareStatus.AWAITING_SCAN;
    }

    void markScanned(String doctorEmail, String code, Instant now) {
        this.consumed = true;
        this.requested = true;
        this.doctor = doctorEmail;
        this.scannedAt = now;
        this.approvalExpiresAt = now.plusSeconds(600);
        this.verificationCode = code;
        this.status = ShareStatus.PENDING_APPROVAL;
    }

    void markApproved(Instant now) {
        int minutes = durationMinutes != null
                ? durationMinutes
                : (int) Math.max(1, java.time.Duration.between(
                        createdAt != null ? createdAt : now,
                        expiresAt != null ? expiresAt : now.plusSeconds(1800)).toMinutes());
        this.approved = true;
        this.approvedAt = now;
        this.expiresAt = now.plusSeconds(minutes * 60L);
        this.status = ShareStatus.ACTIVE;
    }

    void markDenied(Instant now, String reason) {
        this.status = ShareStatus.DENIED;
        this.deniedAt = now;
        this.revoked = false;
        this.decisionReason = reason;
        this.extensionRequestedMinutes = null;
        this.extensionRequestedAt = null;
    }

    void markRevoked(Instant now, String reason) {
        this.status = ShareStatus.REVOKED;
        this.revoked = true;
        this.revokedAt = now;
        this.decisionReason = reason;
        this.extensionRequestedMinutes = null;
        this.extensionRequestedAt = null;
    }
}

interface ShareSessionRepository extends JpaRepository<ShareSession, String> {
    Optional<ShareSession> findFirstByTokenHash(String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from ShareSession s where s.tokenHash=:hash")
    Optional<ShareSession> lockByTokenHash(@Param("hash") String hash);

    List<ShareSession> findByOwnerOrderByCreatedAtDesc(String owner);

    List<ShareSession> findByDoctorOrderByCreatedAtDesc(String doctor);

    List<ShareSession> findByOwner(String owner);

    List<ShareSession> findByDoctor(String doctor);
}

@Entity
@Table(name = "patient_profiles")
class PatientProfile {
    @Id
    String owner;
    @Lob
    @Column(nullable = false)
    String encryptedPayload;
    @Column(nullable = false)
    Instant updatedAt;

    protected PatientProfile() {
    }

    PatientProfile(String owner, String encryptedPayload, Instant updatedAt) {
        this.owner = owner;
        this.encryptedPayload = encryptedPayload;
        this.updatedAt = updatedAt;
    }
}

interface PatientProfileRepository extends JpaRepository<PatientProfile, String> {
}

@Entity
@Table(name = "health_documents")
class HealthDocument {
    @Id
    String id;
    @Column(nullable = false)
    String owner;
    @Column(nullable = false, length = 160)
    String title;
    @Column(nullable = false, length = 40)
    String type;
    @Column(nullable = false, length = 40)
    String contentType;
    @Column(nullable = false, length = 120)
    String fileName;
    @Column(length = 40)
    String visitDate;
    @Column(length = 160)
    String facilityName;
    @Column(length = 2000)
    String diagnosis;
    @Lob
    @Column(nullable = false)
    String encryptedContent;
    @Column(nullable = false)
    Instant createdAt;

    protected HealthDocument() {
    }

    HealthDocument(String id, String owner, String title, String type, String contentType,
            String fileName, String visitDate, String facilityName, String diagnosis,
            String encryptedContent, Instant createdAt) {
        this.id = id;
        this.owner = owner;
        this.title = title;
        this.type = type;
        this.contentType = contentType;
        this.fileName = fileName;
        this.visitDate = visitDate;
        this.facilityName = facilityName;
        this.diagnosis = diagnosis;
        this.encryptedContent = encryptedContent;
        this.createdAt = createdAt;
    }
}

interface HealthDocumentRepository extends JpaRepository<HealthDocument, String> {
    List<HealthDocument> findByOwnerOrderByCreatedAtDesc(String owner);

    @Query("select document from HealthDocument document where document.owner = :owner order by document.createdAt desc")
    Stream<HealthDocument> streamByOwner(@Param("owner") String owner);

    Optional<HealthDocument> findByIdAndOwner(String id, String owner);
}

@Entity
@Table(name = "health_reminders")
class HealthReminder {
    @Id
    String id;
    @Column(nullable = false)
    String owner;
    @Lob
    @Column(nullable = false)
    String encryptedPayload;
    @Column(nullable = false)
    Instant dueAt;
    @Column(nullable = false)
    boolean repeatDaily;
    @Column(nullable = false)
    Instant createdAt;

    protected HealthReminder() {
    }

    HealthReminder(String id, String owner, String encryptedPayload, Instant dueAt,
            boolean repeatDaily, Instant createdAt) {
        this.id = id;
        this.owner = owner;
        this.encryptedPayload = encryptedPayload;
        this.dueAt = dueAt;
        this.repeatDaily = repeatDaily;
        this.createdAt = createdAt;
    }
}

interface HealthReminderRepository extends JpaRepository<HealthReminder, String> {
    List<HealthReminder> findByOwnerOrderByDueAtAsc(String owner);

    Optional<HealthReminder> findByIdAndOwner(String id, String owner);
}

enum DoseLogStatus {
    PENDING,
    TAKEN,
    SNOOZED,
    SKIPPED,
    MISSED
}

@Entity
@Table(name = "dose_logs", uniqueConstraints = @UniqueConstraint(
        name = "uq_dose_log_occurrence",
        columnNames = { "owner", "reminder_id", "scheduled_at" }))
class DoseLog {
    @Id
    String id;
    @Column(nullable = false)
    String owner;
    @Column(name = "reminder_id", nullable = false)
    String reminderId;
    @Column(name = "scheduled_at", nullable = false)
    Instant scheduledAt;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    DoseLogStatus status;
    @Column(nullable = false)
    int snoozeCount;
    Instant snoozedUntil;
    @Column(nullable = false)
    Instant updatedAt;

    protected DoseLog() {
    }

    DoseLog(String id, String owner, String reminderId, Instant scheduledAt, Instant updatedAt) {
        this.id = id;
        this.owner = owner;
        this.reminderId = reminderId;
        this.scheduledAt = scheduledAt;
        this.status = DoseLogStatus.PENDING;
        this.updatedAt = updatedAt;
    }
}

interface DoseLogRepository extends JpaRepository<DoseLog, String> {
    Optional<DoseLog> findByOwnerAndReminderIdAndScheduledAt(String owner, String reminderId, Instant scheduledAt);

    Optional<DoseLog> findByIdAndOwner(String id, String owner);

    List<DoseLog> findByOwnerAndScheduledAtBetweenOrderByScheduledAtAsc(
            String owner, Instant start, Instant end);
}

@Entity
@Table(name = "appointments")
class HealthAppointment {
    @Id
    String id;
    @Column(nullable = false)
    String owner;
    @Lob
    @Column(nullable = false)
    String encryptedPayload;
    @Column(nullable = false)
    Instant startsAt;
    @Column(nullable = false, length = 16)
    String status;
    @Column(nullable = false)
    Instant createdAt;

    protected HealthAppointment() {
    }

    HealthAppointment(String id, String owner, String encryptedPayload, Instant startsAt, Instant createdAt) {
        this.id = id;
        this.owner = owner;
        this.encryptedPayload = encryptedPayload;
        this.startsAt = startsAt;
        this.status = "BOOKED";
        this.createdAt = createdAt;
    }
}

interface HealthAppointmentRepository extends JpaRepository<HealthAppointment, String> {
    List<HealthAppointment> findByOwnerOrderByStartsAtAsc(String owner);

    Optional<HealthAppointment> findByIdAndOwner(String id, String owner);
}

@Entity
@Table(name = "doctor_contributions")
class DoctorContribution {
    @Id
    String id;
    @Column(nullable = false)
    String owner;
    @Column(nullable = false)
    String doctor;
    @Column(nullable = false)
    String shareId;
    @Column(nullable = false, length = 20)
    String status;
    @Lob
    @Column(nullable = false)
    String encryptedPayload;
    @Column(nullable = false)
    Instant createdAt;
    Instant reviewedAt;

    protected DoctorContribution() {
    }

    DoctorContribution(String id, String owner, String doctor, String shareId,
            String status, String encryptedPayload, Instant createdAt) {
        this.id = id;
        this.owner = owner;
        this.doctor = doctor;
        this.shareId = shareId;
        this.status = status;
        this.encryptedPayload = encryptedPayload;
        this.createdAt = createdAt;
    }
}

interface DoctorContributionRepository extends JpaRepository<DoctorContribution, String> {
    List<DoctorContribution> findByOwnerOrderByCreatedAtDesc(String owner);

    List<DoctorContribution> findByDoctor(String doctor);

    List<DoctorContribution> findByDoctorOrderByCreatedAtDesc(String doctor);

    List<DoctorContribution> findByShareIdAndStatus(String shareId, String status);
}

@Entity
@Table(name = "family_members")
class FamilyMember {
    @Id
    String id;
    @Column(nullable = false)
    String owner;
    @Lob
    @Column(nullable = false)
    String encryptedPayload;
    @Column(nullable = false)
    Instant createdAt;

    protected FamilyMember() {
    }

    FamilyMember(String id, String owner, String encryptedPayload, Instant createdAt) {
        this.id = id;
        this.owner = owner;
        this.encryptedPayload = encryptedPayload;
        this.createdAt = createdAt;
    }
}

interface FamilyMemberRepository extends JpaRepository<FamilyMember, String> {
    List<FamilyMember> findByOwnerOrderByCreatedAtAsc(String owner);

    Optional<FamilyMember> findByIdAndOwner(String id, String owner);

    void deleteByOwner(String owner);
}

@Entity
@Table(name = "audit_events")
class AuditEvent {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long sequence;
    @Column(nullable = false)
    Instant at;
    @Column(nullable = false)
    String actor;
    @Column(nullable = false)
    String subjectOwner;
    @Column(nullable = false)
    String action;
    @Column(nullable = false)
    String resource;
    String device;
    @Column(nullable = false)
    String previousMac;
    @Column(nullable = false)
    String mac;

    protected AuditEvent() {
    }

    AuditEvent(Instant at, String actor, String subjectOwner, String action, String resource, String device,
            String previousMac, String mac) {
        this.at = at;
        this.actor = actor;
        this.subjectOwner = subjectOwner;
        this.action = action;
        this.resource = resource;
        this.device = device;
        this.previousMac = previousMac;
        this.mac = mac;
    }
}

interface AuditEventRepository extends JpaRepository<AuditEvent, Long> {
    List<AuditEvent> findAllByOrderBySequenceAsc();

    List<AuditEvent> findBySubjectOwnerOrderBySequenceAsc(String subjectOwner);

    List<AuditEvent> findByActorOrSubjectOwner(String actor, String subjectOwner);
}

@Entity
@Table(name = "security_alerts")
class SecurityAlert {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @Column(nullable = false, length = 40)
    String category;
    @Column(nullable = false, length = 20)
    String severity;
    @Column(nullable = false, length = 160)
    String source;
    @Column(nullable = false, length = 500)
    String description;
    @Column(nullable = false)
    Instant createdAt;
    @Column(nullable = false)
    Instant lastSeenAt;
    @Column(nullable = false)
    int occurrences;
    @Column(nullable = false)
    boolean acknowledged;

    protected SecurityAlert() {
    }
}

interface SecurityAlertRepository extends JpaRepository<SecurityAlert, Long> {
    List<SecurityAlert> findTop100ByOrderByLastSeenAtDesc();

    List<SecurityAlert> findBySource(String source);

    Optional<SecurityAlert> findFirstByCategoryAndSourceAndAcknowledgedFalseAndLastSeenAtAfterOrderByLastSeenAtDesc(
            String category, String source, Instant after);
}

@Entity
@Table(name = "consent_records")
class ConsentRecord {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @Column(nullable = false, length = 254)
    String owner;
    @Column(nullable = false, length = 40)
    String policyVersion;
    @Column(nullable = false, length = 64)
    String policyHash;
    @Lob
    @Column(nullable = false)
    String policyText;
    @Lob
    @Column(nullable = false)
    String scopes;
    @Column(nullable = false, length = 20)
    String action;
    @Column(nullable = false)
    Instant recordedAt;

    protected ConsentRecord() {
    }

    ConsentRecord(String owner, String policyVersion, String policyHash, String policyText,
            String scopes, String action, Instant recordedAt) {
        this.owner = owner;
        this.policyVersion = policyVersion;
        this.policyHash = policyHash;
        this.policyText = policyText;
        this.scopes = scopes;
        this.action = action;
        this.recordedAt = recordedAt;
    }
}

interface ConsentRecordRepository extends JpaRepository<ConsentRecord, Long> {
    List<ConsentRecord> findByOwnerOrderByRecordedAtAsc(String owner);
}

@Entity
@Table(name = "trusted_devices")
class TrustedDevice {
    @Id
    String id;
    @Column(nullable = false, length = 254)
    String owner;
    @Column(nullable = false, length = 180)
    String label;
    @Lob
    @Column(nullable = false)
    String publicKey;
    @Lob
    String encryptedFcmToken;
    @Column(nullable = false)
    Instant createdAt;
    @Column(nullable = false)
    Instant lastSeenAt;
    @Column(nullable = false)
    boolean active;

    protected TrustedDevice() {
    }
}

interface TrustedDeviceRepository extends JpaRepository<TrustedDevice, String> {
    Optional<TrustedDevice> findByOwnerAndId(String owner, String id);

    List<TrustedDevice> findByOwnerAndActiveTrue(String owner);

    boolean existsByOwnerAndId(String owner, String id);

    long countByOwnerAndActiveTrue(String owner);

    void deleteByOwner(String owner);
}
