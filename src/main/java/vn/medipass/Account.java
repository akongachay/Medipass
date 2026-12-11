package vn.medipass;

import jakarta.persistence.*;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

enum AccountRole {
    PATIENT, DOCTOR, ADMIN
}

enum AccountStatus {
    PENDING_EMAIL, PENDING_DOCTOR_REVIEW, DOCTOR_REJECTED, ACTIVE, SUSPENDED, CLOSURE_REQUESTED, CLOSED
}

@Entity
@Table(name = "accounts", uniqueConstraints = @UniqueConstraint(columnNames = "email"))
class Account {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;

    @Column(nullable = false, unique = true, length = 254)
    String email;

    @Column(nullable = false)
    String passwordHash;

    @Column(nullable = false, length = 120)
    String fullName;

    @Column(length = 160)
    String facilityName;

    @Column(unique = true, length = 36)
    String auditIdentity;

    Instant consentGivenAt;
    Instant consentWithdrawnAt;
    String consentPolicyVersion;
    String consentPolicyHash;
    @Lob
    String consentPolicyText;
    @Lob
    String consentScopes;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    AccountRole role;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    AccountStatus status;

    Instant emailVerifiedAt;
    Instant doctorVerifiedAt;
    String licenseNumber;

    @Lob
    String encryptedLicenseDocument;
    String licenseDocumentName;
    String licenseDocumentType;
    String reviewNote;

    @Enumerated(EnumType.STRING)
    AccountStatus statusBeforeSuspension;

    @Enumerated(EnumType.STRING)
    AccountStatus statusBeforeClosure;

    String otpHash;
    Instant otpExpiresAt;
    Instant otpLastSentAt;
    Instant otpWindowStartedAt;
    int otpSendCount;
    int otpAttempts;
    String otpPurpose;

    @Column(nullable = false)
    Instant createdAt;

    @Column(nullable = false)
    Instant updatedAt;

    @Version
    long version;

    protected Account() {}

    boolean canAuthenticate() {
        return status == AccountStatus.ACTIVE;
    }

    void clearOtp() {
        otpHash = null;
        otpExpiresAt = null;
        otpLastSentAt = null;
        otpAttempts = 0;
        otpPurpose = null;
    }
}

interface AccountRepository extends JpaRepository<Account, Long> {
    Optional<Account> findByEmailIgnoreCase(String email);
    Optional<Account> findByAuditIdentity(String auditIdentity);
    List<Account> findAllByOrderByCreatedAtDesc();
}
