package vn.medipass;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.stream.Stream;

@RestController
@RequestMapping("/api/account")
class AccountDataController {
    private final AccountRepository accounts;
    private final HealthRecordRepository records;
    private final PatientProfileRepository profiles;
    private final HealthDocumentRepository documents;
    private final HealthReminderRepository reminders;
    private final FamilyMemberRepository familyMembers;
    private final ShareSessionRepository shares;
    private final DoctorContributionRepository contributions;
    private final CryptoService crypto;
    private final AuditService audit;
    private final SecurityAlertService securityAlerts;
    private final PrivacyConsentLedger consentLedger;
    private final TrustedDeviceRepository trustedDevices;
    private final ObjectMapper json;
    private final TransactionTemplate readTransaction;

    AccountDataController(AccountRepository accounts, HealthRecordRepository records,
            PatientProfileRepository profiles, HealthDocumentRepository documents,
            HealthReminderRepository reminders, FamilyMemberRepository familyMembers, ShareSessionRepository shares,
            DoctorContributionRepository contributions, CryptoService crypto,
            AuditService audit, SecurityAlertService securityAlerts,
            PrivacyConsentLedger consentLedger, TrustedDeviceRepository trustedDevices,
            ObjectMapper json,
            PlatformTransactionManager transactionManager) {
        this.accounts = accounts;
        this.records = records;
        this.profiles = profiles;
        this.documents = documents;
        this.reminders = reminders;
        this.familyMembers = familyMembers;
        this.shares = shares;
        this.contributions = contributions;
        this.crypto = crypto;
        this.audit = audit;
        this.securityAlerts = securityAlerts;
        this.consentLedger = consentLedger;
        this.trustedDevices = trustedDevices;
        this.json = json;
        this.readTransaction = new TransactionTemplate(transactionManager);
        this.readTransaction.setReadOnly(true);
    }

    @GetMapping("/export")
    @PreAuthorize("isAuthenticated()")
    ResponseEntity<StreamingResponseBody> export(Authentication authentication) {
        String email = authentication.getName();
        Account account = account(email);
        requireNonAdmin(account);
        StreamingResponseBody body = output -> {
            try {
                readTransaction.executeWithoutResult(status -> {
                    try {
                        writeExport(email, output);
                    } catch (IOException error) {
                        throw new UncheckedIOException(error);
                    }
                });
            } catch (UncheckedIOException error) {
                throw error.getCause();
            }
        };
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"medipass-export.zip\"")
                .contentType(MediaType.parseMediaType("application/zip"))
                .body(body);
    }

    private void writeExport(String email, OutputStream output) throws IOException {
        Account account = account(email);
        try (ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("exportedAt", Instant.now());
            manifest.put("account", Map.of(
                    "email", account.email,
                    "fullName", account.fullName,
                    "role", account.role.name(),
                    "facilityName", Objects.toString(account.facilityName, "")));
            manifest.put("consentGivenAt", account.consentGivenAt);
            manifest.put("consentWithdrawnAt", account.consentWithdrawnAt);
            manifest.put("consentHistory", consentLedger.history(account.email));
            if (account.role == AccountRole.PATIENT) {
                manifest.put("profile", profiles.findById(account.email)
                        .map(profile -> decryptJson(profile.encryptedPayload)).orElse(Map.of()));
                manifest.put("records", records.findByOwnerOrderByCreatedAtDesc(account.email).stream()
                        .map(record -> exportRecord(record)).toList());
                manifest.put("reminders", reminders.findByOwnerOrderByDueAtAsc(account.email).stream()
                        .map(reminder -> exportReminder(reminder)).toList());
                manifest.put("familyMembers", familyMembers.findByOwnerOrderByCreatedAtAsc(account.email).stream()
                        .map(member -> decryptJson(member.encryptedPayload)).toList());
                manifest.put("contributions", contributions.findByOwnerOrderByCreatedAtDesc(account.email).stream()
                        .map(contribution -> exportContribution(contribution)).toList());
                manifest.put("accessLog", audit.listForOwner(account.email));
                List<Map<String, Object>> exportedDocuments = new ArrayList<>();
                try (Stream<HealthDocument> ownedDocuments = documents.streamByOwner(account.email)) {
                    ownedDocuments.forEach(document -> {
                        String path = "documents/" + document.id + "-" + safeFilename(document.fileName);
                        byte[] documentBytes = Base64.getDecoder().decode(crypto.decrypt(document.encryptedContent));
                        try {
                            put(zip, path, documentBytes);
                        } catch (IOException error) {
                            throw new UncheckedIOException(error);
                        } finally {
                            Arrays.fill(documentBytes, (byte) 0);
                        }
                        Map<String, Object> metadata = new LinkedHashMap<>();
                        metadata.put("id", document.id);
                        metadata.put("title", document.title);
                        metadata.put("type", document.type);
                        metadata.put("contentType", document.contentType);
                        metadata.put("fileName", document.fileName);
                        metadata.put("visitDate", document.visitDate);
                        metadata.put("facilityName", document.facilityName);
                        metadata.put("diagnosis", document.diagnosis);
                        metadata.put("createdAt", document.createdAt);
                        metadata.put("path", path);
                        exportedDocuments.add(metadata);
                    });
                }
                manifest.put("documents", exportedDocuments);
            }
            if (account.role == AccountRole.DOCTOR && account.encryptedLicenseDocument != null) {
                String path = "license/" + safeFilename(Objects.toString(account.licenseDocumentName, "license"));
                put(zip, path, Base64.getDecoder().decode(crypto.decrypt(account.encryptedLicenseDocument)));
                manifest.put("licenseDocument", Map.of(
                        "fileName", Objects.toString(account.licenseDocumentName, "license"),
                        "contentType", Objects.toString(account.licenseDocumentType, "application/octet-stream"),
                        "path", path));
            }
            put(zip, "manifest.json", json.writeValueAsBytes(manifest));
        }
    }

    @PostMapping("/consent/withdraw")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    Map<String, String> withdrawConsent(Authentication authentication) {
        Account account = account(authentication.getName());
        requireNonAdmin(account);
        if (account.consentGivenAt == null || account.consentWithdrawnAt != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "There is no active consent to withdraw.");
        }
        Instant now = Instant.now();
        account.consentWithdrawnAt = now;
        consentLedger.withdraw(account);
        String reason = "Rút lại đồng ý xử lý dữ liệu";
        shares.findByOwner(account.email)
                .forEach(share -> ShareSessionSupport.revokeAndCancelPending(share, contributions, reason, now));
        shares.findByDoctor(account.email)
                .forEach(share -> ShareSessionSupport.revokeAndCancelPending(share, contributions, reason, now));
        audit.append(account.email, account.email, "CONSENT_WITHDRAWN", "All active share sessions revoked");
        return Map.of("status", "consent_withdrawn");
    }

    @PostMapping("/consent/accept")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    Map<String, String> acceptConsent(Authentication authentication) {
        Account account = account(authentication.getName());
        requireNonAdmin(account);
        account.consentGivenAt = Instant.now();
        account.consentWithdrawnAt = null;
        account.consentPolicyVersion = PrivacyConsentPolicy.VERSION;
        account.consentPolicyHash = PrivacyConsentPolicy.hash();
        account.consentPolicyText = PrivacyConsentPolicy.TEXT;
        account.consentScopes = String.join(",", PrivacyConsentPolicy.SCOPES);
        consentLedger.accept(account.email);
        audit.append(account.email, account.email, "PRIVACY_CONSENT_ACCEPTED",
                account.consentPolicyVersion + "|" + account.consentPolicyHash);
        return Map.of("status", "consent_active");
    }

    @DeleteMapping
    @PreAuthorize("isAuthenticated()")
    @Transactional
    ResponseEntity<Void> permanentlyDelete(Authentication authentication, HttpServletResponse response) {
        Account account = account(authentication.getName());
        requireNonAdmin(account);
        String email = account.email;
        shares.deleteAll(shares.findByOwner(email));
        shares.deleteAll(shares.findByDoctor(email));
        contributions.findByDoctor(email).forEach(contribution -> contribution.doctor = "deleted");
        contributions.deleteAll(contributions.findByOwnerOrderByCreatedAtDesc(email));
        records.deleteAll(records.findByOwnerOrderByCreatedAtDesc(email));
        profiles.deleteById(email);
        documents.deleteAll(documents.findByOwnerOrderByCreatedAtDesc(email));
        reminders.deleteAll(reminders.findByOwnerOrderByDueAtAsc(email));
        familyMembers.deleteByOwner(email);
        trustedDevices.deleteByOwner(email);
        securityAlerts.anonymizeSource(email);
        accounts.delete(account);
        audit.append("SYSTEM", "SYSTEM", "ACCOUNT_PERMANENTLY_DELETED", "");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        return ResponseEntity.noContent().build();
    }

    private Account account(String email) {
        return accounts.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
    }

    private static void requireNonAdmin(Account account) {
        if (account.role == AccountRole.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Administrator accounts cannot use patient data controls.");
        }
    }

    private Map<String, Object> exportRecord(HealthRecord record) {
        Map<String, Object> result = decryptJson(record.encryptedPayload);
        result.put("id", record.id);
        result.put("createdAt", record.createdAt);
        return result;
    }

    private Map<String, Object> exportReminder(HealthReminder reminder) {
        Map<String, Object> result = decryptJson(reminder.encryptedPayload);
        result.put("id", reminder.id);
        result.put("dueAt", reminder.dueAt);
        result.put("repeatDaily", reminder.repeatDaily);
        return result;
    }

    private Map<String, Object> exportContribution(DoctorContribution contribution) {
        Map<String, Object> result = decryptJson(contribution.encryptedPayload);
        result.put("id", contribution.id);
        result.put("doctor", contribution.doctor);
        result.put("status", contribution.status);
        result.put("createdAt", contribution.createdAt);
        return result;
    }

    private Map<String, Object> decryptJson(String encrypted) {
        try {
            return json.readValue(crypto.decrypt(encrypted), new TypeReference<>() {
            });
        } catch (Exception error) {
            throw new IllegalStateException("Could not decrypt account export data.", error);
        }
    }

    private static String safeFilename(String value) {
        String safe = value.replace('\\', '/');
        safe = safe.substring(safe.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "_");
        return safe.isBlank() ? "document" : safe.substring(0, Math.min(safe.length(), 100));
    }

    private static void put(ZipOutputStream zip, String path, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(bytes);
        zip.closeEntry();
    }
}
