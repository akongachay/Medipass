package vn.medipass;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import jakarta.servlet.http.HttpServletRequest;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api")
class HealthFeaturesController {
    private static final int MAX_DOCUMENT_BYTES = 5 * 1024 * 1024;
    private static final Set<String> DOCUMENT_TYPES = Set.of("Đơn thuốc", "Xét nghiệm", "Lần khám", "Tài liệu");

    private final PatientProfileRepository profiles;
    private final HealthDocumentRepository documents;
    private final HealthReminderRepository reminders;
    private final DoctorContributionRepository contributions;
    private final ShareSessionRepository shares;
    private final CryptoService crypto;
    private final AuditService audit;
    private final DeviceIdentityService deviceIdentity;
    private final ObjectMapper json;

    HealthFeaturesController(PatientProfileRepository profiles, HealthDocumentRepository documents,
                             HealthReminderRepository reminders, DoctorContributionRepository contributions,
                             ShareSessionRepository shares, CryptoService crypto, AuditService audit,
                             ObjectMapper json, DeviceIdentityService deviceIdentity) {
        this.profiles = profiles;
        this.documents = documents;
        this.reminders = reminders;
        this.contributions = contributions;
        this.shares = shares;
        this.crypto = crypto;
        this.audit = audit;
        this.json = json;
        this.deviceIdentity = deviceIdentity;
    }

    @GetMapping("/profile")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional(readOnly = true)
    Map<String, Object> getProfile(Authentication authentication) {
        return profiles.findById(authentication.getName())
            .map(profile -> profileView(profile, true))
            .orElseGet(() -> profileView(null, false));
    }

    @PutMapping("/profile")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, Object> saveProfile(Authentication authentication, @Valid @RequestBody ProfileInput input) {
        Instant now = Instant.now();
        PatientProfile profile = profiles.findById(authentication.getName())
            .orElseGet(() -> new PatientProfile(authentication.getName(), "{}", now));
        profile.encryptedPayload = encrypt(input);
        profile.updatedAt = now;
        profiles.save(profile);
        audit.append(authentication.getName(), "PROFILE_UPDATED", authentication.getName());
        return profileView(profile, true);
    }

    @GetMapping("/documents")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional(readOnly = true)
    List<Map<String, Object>> patientDocuments(Authentication authentication) {
        return documents.findByOwnerOrderByCreatedAtDesc(authentication.getName()).stream()
            .map(this::documentView).toList();
    }

    @PostMapping(path = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, Object> uploadDocument(Authentication authentication,
                                       @RequestParam("title") @NotBlank @Size(max = 160) String title,
                                       @RequestParam("type") @NotBlank String type,
                                       @RequestParam("clientId") @NotBlank String clientId,
                                       @RequestParam(value = "visitDate", required = false) @Size(max = 40) String visitDate,
                                       @RequestParam(value = "facilityName", required = false) @Size(max = 160) String facilityName,
                                       @RequestParam(value = "diagnosis", required = false) @Size(max = 2000) String diagnosis,
                                       @RequestPart("file") MultipartFile file) {
        if (!DOCUMENT_TYPES.contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Loại tài liệu không hợp lệ.");
        }
        String normalizedVisitDate = visitDate == null || visitDate.isBlank() ? null : visitDate.trim();
        if (normalizedVisitDate != null) {
            try {
                LocalDate.parse(normalizedVisitDate);
            } catch (java.time.format.DateTimeParseException error) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ngày khám cần đúng định dạng YYYY-MM-DD.");
            }
        }
        try {
            UUID.fromString(clientId);
        } catch (IllegalArgumentException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mã tài liệu không hợp lệ.");
        }
        Optional<HealthDocument> existing = documents.findById(clientId);
        if (existing.isPresent()) {
            if (!existing.get().owner.equals(authentication.getName())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Mã tài liệu đã được sử dụng.");
            }
            return documentView(existing.get());
        }
        if (file == null || file.isEmpty() || file.getSize() > MAX_DOCUMENT_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tài liệu phải có dung lượng tối đa 5 MB.");
        }
        try {
            byte[] content = file.getBytes();
            String contentType = validImageType(content, file.getContentType());
            if (contentType == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Chỉ chấp nhận ảnh JPEG hoặc PNG hợp lệ.");
            }
            try {
                HealthDocument document = new HealthDocument(clientId, authentication.getName(), title.trim(), type,
                    contentType, safeFilename(file.getOriginalFilename()), normalizedVisitDate,
                    facilityName == null || facilityName.isBlank() ? null : facilityName.trim(),
                    diagnosis == null || diagnosis.isBlank() ? null : diagnosis.trim(),
                    crypto.encrypt(Base64.getEncoder().encodeToString(content)),
                    Instant.now());
                documents.save(document);
                audit.append(authentication.getName(), "DOCUMENT_UPLOADED", clientId);
                return documentView(document);
            } finally {
                Arrays.fill(content, (byte) 0);
            }
        } catch (IOException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Không đọc được ảnh tải lên.", error);
        }
    }

    @DeleteMapping("/documents/{id}")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, String> deleteDocument(Authentication authentication, @PathVariable String id) {
        HealthDocument document = documents.findByIdAndOwner(id, authentication.getName())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        documents.delete(document);
        audit.append(authentication.getName(), "DOCUMENT_DELETED", id);
        return Map.of("status", "deleted");
    }

    @GetMapping("/shares/{shareId}/profile")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional
    Map<String, Object> sharedProfile(Authentication authentication, @PathVariable String shareId, HttpServletRequest request) {
        ShareSession share = activeDoctorShare(authentication.getName(), shareId);
        if (!scopes(share).contains("Hồ sơ tóm tắt")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Phiên này không được cấp quyền xem hồ sơ tóm tắt.");
        }
        PatientProfile profile = profiles.findById(share.owner)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bệnh nhân chưa tạo hồ sơ tóm tắt."));
        audit.append(authentication.getName(), share.owner, "SHARED_PROFILE_READ", shareId,
            deviceIdentity.labelForAudit(authentication.getName(), request));
        return profileView(profile, true);
    }

    @GetMapping("/shares/{shareId}/documents")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional(readOnly = true)
    List<Map<String, Object>> sharedDocuments(Authentication authentication, @PathVariable String shareId) {
        ShareSession share = activeDoctorShare(authentication.getName(), shareId);
        List<String> scope = scopes(share);
        return documents.findByOwnerOrderByCreatedAtDesc(share.owner).stream()
            .filter(document -> documentAllowed(scope, document))
            .map(this::documentView).toList();
    }

    @GetMapping("/shares/{shareId}/documents/{documentId}/content")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional
    ResponseEntity<byte[]> sharedDocumentContent(Authentication authentication, @PathVariable String shareId,
                                                  @PathVariable String documentId, HttpServletRequest request) {
        ShareSession share = activeDoctorShare(authentication.getName(), shareId);
        HealthDocument document = documents.findByIdAndOwner(documentId, share.owner)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!documentAllowed(scopes(share), document)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Tài liệu không thuộc phạm vi chia sẻ.");
        }
        byte[] content = Base64.getDecoder().decode(crypto.decrypt(document.encryptedContent));
        audit.append(authentication.getName(), share.owner, "SHARED_DOCUMENT_READ", document.id,
            deviceIdentity.labelForAudit(authentication.getName(), request));
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + document.fileName + "\"")
            .contentType(MediaType.parseMediaType(document.contentType))
            .body(content);
    }

    @GetMapping("/reminders")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional(readOnly = true)
    List<Map<String, Object>> reminders(Authentication authentication) {
        return reminders.findByOwnerOrderByDueAtAsc(authentication.getName()).stream()
            .map(this::reminderView).toList();
    }

    @PostMapping("/reminders")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, Object> createReminder(Authentication authentication, @Valid @RequestBody ReminderInput input) {
        if (!Set.of("MEDICATION", "FOLLOW_UP").contains(input.type())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Loại nhắc không hợp lệ.");
        }
        Map<String, Object> payload = Map.of("type", input.type(), "title", input.title().trim(),
            "details", input.details() == null ? "" : input.details().trim());
        HealthReminder reminder = new HealthReminder(UUID.randomUUID().toString(), authentication.getName(),
            encrypt(payload), input.dueAt(), input.repeatDaily(), Instant.now());
        reminders.save(reminder);
        audit.append(authentication.getName(), "REMINDER_CREATED", reminder.id);
        return reminderView(reminder);
    }

    @DeleteMapping("/reminders/{id}")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, String> deleteReminder(Authentication authentication, @PathVariable String id) {
        HealthReminder reminder = reminders.findByIdAndOwner(id, authentication.getName())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        reminders.delete(reminder);
        audit.append(authentication.getName(), "REMINDER_DELETED", id);
        return Map.of("status", "deleted");
    }

    @GetMapping("/contributions")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional(readOnly = true)
    List<Map<String, Object>> patientContributions(Authentication authentication) {
        return contributions.findByOwnerOrderByCreatedAtDesc(authentication.getName()).stream()
            .map(this::contributionView).toList();
    }

    @PostMapping("/shares/{shareId}/contributions")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional
    Map<String, Object> createContribution(Authentication authentication, @PathVariable String shareId,
                                           @Valid @RequestBody ContributionInput input) {
        ShareSession share = activeDoctorShare(authentication.getName(), shareId);
        if (!Boolean.TRUE.equals(share.allowDoctorNotes)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bệnh nhân chưa cho phép gửi ghi chú hoặc đơn thuốc.");
        }
        if (!Set.of("NOTE", "PRESCRIPTION").contains(input.type())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Loại ghi chú không hợp lệ.");
        }
        Instant now = Instant.now();
        Map<String, Object> payload = Map.of("type", input.type(), "title", input.title().trim(),
            "content", input.content().trim());
        DoctorContribution contribution = new DoctorContribution(UUID.randomUUID().toString(), share.owner,
            authentication.getName(), shareId, "PENDING", encrypt(payload), now);
        contributions.save(contribution);
        audit.append(authentication.getName(), share.owner, "DOCTOR_CONTRIBUTION_SUBMITTED", contribution.id);
        return contributionView(contribution);
    }

    @PostMapping("/contributions/{id}/approve")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, Object> approveContribution(Authentication authentication, @PathVariable String id) {
        DoctorContribution contribution = ownedContribution(authentication.getName(), id);
        requirePending(contribution);
        contribution.status = "APPROVED";
        contribution.reviewedAt = Instant.now();
        audit.append(authentication.getName(), contribution.owner, "DOCTOR_CONTRIBUTION_APPROVED", id);
        return contributionView(contribution);
    }

    @PostMapping("/contributions/{id}/reject")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, Object> rejectContribution(Authentication authentication, @PathVariable String id) {
        DoctorContribution contribution = ownedContribution(authentication.getName(), id);
        requirePending(contribution);
        contribution.status = "REJECTED";
        contribution.reviewedAt = Instant.now();
        audit.append(authentication.getName(), contribution.owner, "DOCTOR_CONTRIBUTION_REJECTED", id);
        return contributionView(contribution);
    }

    private ShareSession activeDoctorShare(String doctor, String shareId) {
        ShareSession share = shares.findById(shareId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!Objects.equals(share.doctor, doctor) || !share.approved || share.revoked
            || !share.expiresAt.isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Phiên chia sẻ không còn hiệu lực.");
        }
        return share;
    }

    private DoctorContribution ownedContribution(String owner, String id) {
        DoctorContribution contribution = contributions.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!contribution.owner.equals(owner)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return contribution;
    }

    private static void requirePending(DoctorContribution contribution) {
        if (!"PENDING".equals(contribution.status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Mục này đã được xử lý.");
        }
    }

    private List<String> scopes(ShareSession share) {
        try {
            return json.readValue(crypto.decrypt(share.encryptedScope), new TypeReference<>() {});
        } catch (Exception error) {
            throw new IllegalStateException("Could not read the encrypted share scope.", error);
        }
    }

    private static boolean documentAllowed(List<String> scopes, HealthDocument document) {
        return scopes.contains("Tất cả hồ sơ") || scopes.contains("Tài liệu")
            || scopes.contains(document.type) || scopes.contains(document.title);
    }

    private Map<String, Object> profileView(PatientProfile profile, boolean exists) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (profile == null) {
            result.put("bloodType", "");
            result.put("allergies", "");
            result.put("chronicConditions", "");
            result.put("currentMedications", "");
            result.put("emergencyContactName", "");
            result.put("emergencyContactPhone", "");
            result.put("updatedAt", "");
            result.put("exists", false);
            return result;
        }
        try {
            result.putAll(json.readValue(crypto.decrypt(profile.encryptedPayload), new TypeReference<>() {}));
        } catch (Exception error) {
            throw new IllegalStateException("Could not read the encrypted patient profile.", error);
        }
        result.put("updatedAt", profile.updatedAt);
        result.put("exists", exists);
        return result;
    }

    private Map<String, Object> documentView(HealthDocument document) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", document.id);
        result.put("title", document.title);
        result.put("type", document.type);
        result.put("contentType", document.contentType);
        result.put("fileName", document.fileName);
        result.put("visitDate", document.visitDate);
        result.put("facilityName", document.facilityName);
        result.put("diagnosis", document.diagnosis);
        result.put("createdAt", document.createdAt);
        return result;
    }

    private Map<String, Object> reminderView(HealthReminder reminder) {
        try {
            Map<String, Object> result = new LinkedHashMap<>(json.readValue(
                crypto.decrypt(reminder.encryptedPayload), new TypeReference<>() {}));
            result.put("id", reminder.id);
            result.put("dueAt", reminder.dueAt);
            result.put("repeatDaily", reminder.repeatDaily);
            return result;
        } catch (Exception error) {
            throw new IllegalStateException("Could not read the encrypted reminder.", error);
        }
    }

    private Map<String, Object> contributionView(DoctorContribution contribution) {
        try {
            Map<String, Object> result = new LinkedHashMap<>(json.readValue(
                crypto.decrypt(contribution.encryptedPayload), new TypeReference<>() {}));
            result.put("id", contribution.id);
            result.put("shareId", contribution.shareId);
            result.put("doctor", contribution.doctor);
            result.put("status", contribution.status);
            result.put("createdAt", contribution.createdAt);
            result.put("reviewedAt", contribution.reviewedAt);
            return result;
        } catch (Exception error) {
            throw new IllegalStateException("Could not read the encrypted doctor contribution.", error);
        }
    }

    private String encrypt(Object value) {
        try {
            return crypto.encrypt(json.writeValueAsString(value));
        } catch (Exception error) {
            throw new IllegalArgumentException("Could not encode health data.", error);
        }
    }

    private static String validImageType(byte[] bytes, String contentType) {
        if ("image/jpeg".equals(contentType) && bytes.length >= 3
            && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff) {
            return "image/jpeg";
        }
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
        if ("image/png".equals(contentType) && bytes.length >= png.length
            && Arrays.equals(Arrays.copyOf(bytes, png.length), png)) {
            return "image/png";
        }
        return null;
    }

    private static String safeFilename(String original) {
        if (original == null || original.isBlank()) return "health-document";
        String base = original.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "_");
        return base.substring(0, Math.min(base.length(), 120));
    }

    record ProfileInput(@Size(max = 120) String bloodType, @Size(max = 2000) String allergies,
                        @Size(max = 2000) String chronicConditions, @Size(max = 2000) String currentMedications,
                        @Size(max = 120) String emergencyContactName, @Size(max = 40) String emergencyContactPhone) {}

    record ReminderInput(@NotBlank @Size(max = 20) String type, @NotBlank @Size(max = 160) String title,
                         @Size(max = 1000) String details, @NotNull Instant dueAt, boolean repeatDaily) {}

    record ContributionInput(@NotBlank @Size(max = 20) String type, @NotBlank @Size(max = 160) String title,
                             @NotBlank @Size(max = 4000) String content) {}
}
