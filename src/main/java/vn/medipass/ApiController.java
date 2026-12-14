package vn.medipass;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import java.security.SecureRandom;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.io.ByteArrayOutputStream;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.client.j2se.MatrixToImageWriter;

@RestController
@RequestMapping("/api")
public class ApiController {
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private final HealthRecordRepository records;
    private final ShareSessionRepository shares;
    private final DoctorContributionRepository contributions;
    private final CryptoService crypto;
    private final AuditService audit;
    private final ObjectMapper json;
    private final AccountRepository accounts;
    private final SecurityAlertService securityAlerts;
    private final FcmPushService push;
    private final DeviceIdentityService deviceIdentity;
    private final PatientProfileRepository profiles;
    private final HealthDocumentRepository documents;
    private final String publicOrigin;

    public ApiController(HealthRecordRepository records, ShareSessionRepository shares,
            DoctorContributionRepository contributions, CryptoService crypto, AuditService audit, ObjectMapper json,
            AccountRepository accounts, SecurityAlertService securityAlerts, FcmPushService push,
            DeviceIdentityService deviceIdentity) {
        this(records, shares, contributions, crypto, audit, json, accounts, securityAlerts, push, deviceIdentity, null,
                null, "http://localhost:8091");
    }

    @Autowired
    public ApiController(HealthRecordRepository records, ShareSessionRepository shares,
            DoctorContributionRepository contributions, CryptoService crypto, AuditService audit, ObjectMapper json,
            AccountRepository accounts, SecurityAlertService securityAlerts, FcmPushService push,
            DeviceIdentityService deviceIdentity, PatientProfileRepository profiles, HealthDocumentRepository documents,
            @Value("${medipass.webauthn-origin:http://localhost:8091}") String publicOrigin) {
        this.records = records;
        this.shares = shares;
        this.contributions = contributions;
        this.crypto = crypto;
        this.audit = audit;
        this.json = json;
        this.accounts = accounts;
        this.securityAlerts = securityAlerts;
        this.push = push;
        this.deviceIdentity = deviceIdentity;
        this.profiles = profiles;
        this.documents = documents;
        this.publicOrigin = publicOrigin;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok", "service", "MediPass API");
    }

    @GetMapping("/auth/csrf")
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("token", token.getToken());
    }

    @GetMapping("/auth/me")
    public Map<String, Object> me(Authentication a) {
        Account account = accounts.findByEmailIgnoreCase(a.getName()).orElseThrow();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("email", account.email);
        result.put("fullName", account.fullName);
        result.put("facilityName", Objects.toString(account.facilityName, ""));
        result.put("roles", a.getAuthorities().stream().map(Object::toString).toList());
        result.put("consentWithdrawn", account.consentWithdrawnAt != null);
        result.put("consentVersion", account.consentPolicyVersion);
        result.put("consentPolicyHash", account.consentPolicyHash);
        result.put("consentScopes",
                account.consentScopes == null ? List.of() : List.of(account.consentScopes.split(",")));
        return result;
    }

    @GetMapping("/records")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public List<Map<String, Object>> myRecords(Authentication a) {
        List<HealthRecord> rows = records.findByOwnerOrderByCreatedAtDesc(a.getName());
        audit.append(a.getName(), "RECORDS_LIST", rows.size() + " records");
        List<Map<String, Object>> result = new ArrayList<>(rows.stream().map(this::recordView).toList());
        result.addAll(contributions.findByOwnerOrderByCreatedAtDesc(a.getName()).stream()
                .filter(c -> "APPROVED".equals(c.status)).map(this::contributionRecordView).toList());
        return result;
    }

    @PostMapping("/records")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, Object> addRecord(Authentication a, @Valid @RequestBody RecordInput input) {
        String id = UUID.randomUUID().toString();
        Instant now = Instant.now();
        HealthRecord r = new HealthRecord(id, a.getName(), encrypt(recordPayload(
                input.title(), input.type(), Objects.toString(input.date(), now.toString()),
                Objects.toString(input.place(), "Hồ sơ cá nhân"), Objects.toString(input.diagnosis(), ""))), now);
        records.save(r);
        audit.append(a.getName(), "RECORD_CREATE", id);
        return recordView(r);
    }

    @PutMapping("/records/{id}")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, Object> updateRecord(Authentication a, @PathVariable String id,
            @Valid @RequestBody RecordUpdateInput input) {
        HealthRecord record = records.findById(id)
                .filter(row -> row.owner.equals(a.getName()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (record.version != input.version()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Hồ sơ đã được cập nhật ở nơi khác. Hãy tải lại.");
        }
        validateIsoDate(input.date(), "Ngày khám");
        Map<String, Object> payload = recordPayload(
                input.title(), input.type(), input.date(), input.place(), input.diagnosis());
        payload.putAll(readRecordPayload(record));
        payload.put("title", input.title().trim());
        payload.put("type", input.type());
        payload.put("date", input.date());
        payload.put("place", input.place());
        payload.put("diagnosis", Objects.toString(input.diagnosis(), ""));
        record.encryptedPayload = encrypt(payload);
        records.saveAndFlush(record);
        audit.append(a.getName(), "RECORD_UPDATE", id);
        return recordView(record);
    }

    @PostMapping("/prescriptions")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, Object> addPrescription(Authentication a, @Valid @RequestBody PrescriptionInput input) {
        validateIsoDate(input.date(), "Ngày kê đơn");
        Map<String, Object> payload = recordPayload(
                input.title(), "Đơn thuốc", input.date(), input.place(), input.diagnosis());
        payload.put("prescriber", input.prescriber().trim());
        payload.put("medications", input.medications());
        return saveStructuredRecord(a, payload, "PRESCRIPTION_CREATE");
    }

    @PostMapping("/lab-results")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, Object> addLabResult(Authentication a, @Valid @RequestBody LabResultInput input) {
        validateIsoDate(input.sampleDate(), "Ngày lấy mẫu");
        if (input.referenceLow() != null && input.referenceHigh() != null
                && input.referenceLow().compareTo(input.referenceHigh()) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ngưỡng thấp không được lớn hơn ngưỡng cao.");
        }
        String flag = input.referenceLow() != null && input.value().compareTo(input.referenceLow()) < 0 ? "LOW"
                : input.referenceHigh() != null && input.value().compareTo(input.referenceHigh()) > 0 ? "HIGH"
                        : input.referenceLow() == null && input.referenceHigh() == null ? "UNKNOWN" : "NORMAL";
        Map<String, Object> lab = new LinkedHashMap<>();
        lab.put("testName", input.testName().trim());
        lab.put("value", input.value());
        lab.put("unit", input.unit().trim());
        lab.put("referenceLow", input.referenceLow());
        lab.put("referenceHigh", input.referenceHigh());
        lab.put("flag", flag);
        Map<String, Object> payload = recordPayload(
                input.title(), "Xét nghiệm", input.sampleDate(), input.facilityName(), "");
        payload.put("labResult", lab);
        return saveStructuredRecord(a, payload, "LAB_RESULT_CREATE");
    }

    private Map<String, Object> saveStructuredRecord(Authentication authentication,
            Map<String, Object> payload, String auditAction) {
        String id = UUID.randomUUID().toString();
        HealthRecord record = new HealthRecord(id, authentication.getName(), encrypt(payload), Instant.now());
        records.save(record);
        audit.append(authentication.getName(), auditAction, id);
        return recordView(record);
    }

    private static Map<String, Object> recordPayload(String title, String type, String date,
            String place, String diagnosis) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", title.trim());
        payload.put("type", type);
        payload.put("date", date);
        payload.put("place", place);
        payload.put("diagnosis", diagnosis);
        return payload;
    }

    private static void validateIsoDate(String value, String label) {
        try {
            LocalDate.parse(value);
        } catch (java.time.DateTimeException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + " cần đúng định dạng YYYY-MM-DD.");
        }
    }

    private Map<String, Object> readRecordPayload(HealthRecord record) {
        try {
            return json.readValue(crypto.decrypt(record.encryptedPayload), new TypeReference<>() {
            });
        } catch (Exception error) {
            throw new IllegalStateException("Could not read the encrypted health record.", error);
        }
    }

    @DeleteMapping("/records/{id}")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, String> deleteRecord(Authentication a, @PathVariable String id) {
        HealthRecord r = records.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!r.owner.equals(a.getName()))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        records.delete(r);
        audit.append(a.getName(), "RECORD_DELETE", id);
        return Map.of("status", "deleted");
    }

    @PostMapping("/shares")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, Object> createShare(Authentication a, @Valid @RequestBody ShareInput input,
            HttpServletRequest request) {
        Instant now = Instant.now();
        List<String> validScopes = ShareSessionSupport.validateScopes(input.scopes());
        ShareSessionSupport.ShareFilter filter = ShareSessionSupport.validateAndBuildFilter(
                input.lookbackMonths(), input.selectedRecordIds(), input.selectedDocumentIds());
        int qrTtl = input.qrTtlMinutes() == null ? 5 : input.qrTtlMinutes();
        if (!ShareSessionSupport.ALLOWED_QR_TTL_MINUTES.contains(qrTtl)) {
            throw new IllegalArgumentException("Thời hạn mã QR chỉ hỗ trợ 2, 5 hoặc 10 phút.");
        }
        if (input.maxViews() != null && !ShareSessionSupport.ALLOWED_MAX_VIEWS.contains(input.maxViews())) {
            throw new IllegalArgumentException("Số lượt xem tối đa chỉ hỗ trợ 1, 3 hoặc 5 lượt.");
        }
        String token = crypto.randomToken();
        ShareSession s = new ShareSession();
        s.id = UUID.randomUUID().toString();
        s.owner = a.getName();
        s.tokenHash = crypto.sha256(token);
        s.encryptedScope = encrypt(validScopes);
        if (filter.lookbackMonths() != null || filter.hasSpecificSelection()) {
            s.encryptedFilter = encrypt(filter);
        }
        s.allowDoctorNotes = Boolean.TRUE.equals(input.allowDoctorNotes());
        s.durationMinutes = input.durationMinutes();
        s.qrTtlMinutes = qrTtl;
        s.maxViews = input.maxViews();
        s.createdAt = now;
        s.qrExpiresAt = now.plusSeconds(qrTtl * 60L);
        s.expiresAt = s.qrExpiresAt.plusSeconds(600 + input.durationMinutes() * 60L);
        s.status = ShareStatus.AWAITING_SCAN;
        s.consumed = false;
        s.requested = false;
        s.approved = false;
        s.revoked = false;
        shares.save(s);
        audit.append(a.getName(), "SHARE_CREATE", s.id);
        return qrResponsePayload(s, token, validScopes, filter, request);
    }

    @PostMapping("/shares/{id}/regenerate-qr")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, Object> regenerateQr(Authentication a, @PathVariable String id, HttpServletRequest request) {
        ShareSession s = ownedShare(a.getName(), id);
        Instant now = Instant.now();
        ShareStatus current = s.effectiveStatus(now);
        if (s.consumed || s.requested || s.approved || s.revoked
                || (current != ShareStatus.AWAITING_SCAN && current != ShareStatus.EXPIRED)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Không thể tạo lại mã QR cho phiên này.");
        }
        int qrTtl = s.qrTtlMinutes == null ? 5 : s.qrTtlMinutes;
        int duration = s.durationMinutes == null ? 30 : s.durationMinutes;
        String token = crypto.randomToken();
        s.tokenHash = crypto.sha256(token);
        s.qrExpiresAt = now.plusSeconds(qrTtl * 60L);
        s.expiresAt = s.qrExpiresAt.plusSeconds(600 + duration * 60L);
        s.status = ShareStatus.AWAITING_SCAN;
        shares.save(s);
        audit.append(a.getName(), "SHARE_QR_REGENERATED", s.id);
        return qrResponsePayload(s, token, ShareSessionSupport.readScopes(s, crypto, json),
                ShareSessionSupport.readFilter(s, crypto, json), request);
    }

    @PostMapping("/shares/scan")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional
    public Map<String, Object> scan(Authentication a, @Valid @RequestBody ScanInput input) {
        String normalizedToken = ShareSessionSupport.normalizeToken(input.token());
        ShareSession s = shares.lockByTokenHash(crypto.sha256(normalizedToken)).orElse(null);
        if (s == null) {
            securityAlerts.record("QR_INVALID", "MEDIUM", a.getName(), "Mã QR không hợp lệ.");
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "QR không hợp lệ");
        }
        Instant now = Instant.now();
        if (s.consumed || s.revoked || s.effectiveStatus(now) != ShareStatus.AWAITING_SCAN) {
            securityAlerts.record("QR_REPLAY", "HIGH", a.getName(),
                    "Quét lại mã QR đã hết hạn, bị thu hồi hoặc đã dùng.");
            throw new ResponseStatusException(HttpStatus.GONE, "QR đã hết hạn hoặc đã dùng");
        }
        String code = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
        s.markScanned(a.getName(), code, now);
        Account doctor = accounts.findByEmailIgnoreCase(a.getName()).orElseThrow();
        audit.append(a.getName(), s.owner, "SHARE_SCAN_REQUEST", s.id);
        push.notifyUser(s.owner, "SHARE_REQUEST", "Yêu cầu chia sẻ hồ sơ",
                "Bác sĩ " + doctor.fullName + " vừa quét mã QR và đang chờ bạn xác nhận.", s.id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", s.id);
        result.put("patient", s.owner);
        result.put("doctorName", doctor.fullName);
        result.put("doctorFacility", Objects.toString(doctor.facilityName, ""));
        result.put("verificationCode", code);
        result.put("approvalExpiresAt", s.approvalExpiresAt);
        result.put("status", ShareStatus.PENDING_APPROVAL.name());
        return result;
    }

    @PostMapping("/shares/{id}/approve")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, Object> approve(Authentication a, @PathVariable String id) {
        ShareSession s = ownedShare(a.getName(), id);
        Instant now = Instant.now();
        if (s.effectiveStatus(now) != ShareStatus.PENDING_APPROVAL) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Phiên không chờ xác nhận hoặc đã hết hạn");
        }
        s.markApproved(now);
        audit.append(a.getName(), "SHARE_APPROVE", id);
        push.notifyUser(s.doctor, "SHARE_APPROVED", "Đã được cấp quyền xem hồ sơ",
                "Bệnh nhân đã duyệt yêu cầu xem hồ sơ của bạn.", s.id);
        return shareView(s, a.getName(), now);
    }

    @PostMapping("/shares/{id}/deny")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, Object> deny(Authentication a, @PathVariable String id,
            @RequestBody(required = false) ReasonInput input) {
        ShareSession s = ownedShare(a.getName(), id);
        Instant now = Instant.now();
        if (s.effectiveStatus(now) != ShareStatus.PENDING_APPROVAL) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Phiên không chờ xác nhận");
        }
        String reason = cleanReason(input);
        s.markDenied(now, reason);
        audit.append(a.getName(), "SHARE_DENY", id);
        push.notifyUser(s.doctor, "SHARE_DENIED", "Yêu cầu xem hồ sơ bị từ chối",
                reason == null ? "Bệnh nhân đã từ chối yêu cầu xem hồ sơ." : "Bệnh nhân đã từ chối: " + reason, s.id);
        return Map.of("status", ShareStatus.DENIED.name());
    }

    @PostMapping("/shares/{id}/revoke")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, Object> revoke(Authentication a, @PathVariable String id,
            @RequestBody(required = false) ReasonInput input) {
        ShareSession s = ownedShare(a.getName(), id);
        Instant now = Instant.now();
        String reason = cleanReason(input);
        ShareSessionSupport.revokeAndCancelPending(s, contributions, reason, now);
        audit.append(a.getName(), "SHARE_REVOKE", id);
        if (s.doctor != null && !s.doctor.isBlank()) {
            push.notifyUser(s.doctor, "SHARE_REVOKED", "Quyền xem hồ sơ đã bị thu hồi",
                    reason == null ? "Bệnh nhân đã thu hồi quyền truy cập phiên chia sẻ."
                            : "Quyền đã bị thu hồi: " + reason,
                    s.id);
        }
        return Map.of("status", ShareStatus.REVOKED.name());
    }

    @PostMapping("/shares/revoke-all")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, Object> revokeAll(Authentication a, @RequestBody(required = false) ReasonInput input) {
        Instant now = Instant.now();
        String reason = cleanReason(input);
        String effectiveReason = reason != null ? reason : "Bệnh nhân thu hồi tất cả phiên chia sẻ";
        int count = 0;
        Set<String> notifiedDoctors = new HashSet<>();
        for (ShareSession s : shares.findByOwner(a.getName())) {
            ShareStatus status = s.effectiveStatus(now);
            if (status == ShareStatus.AWAITING_SCAN || status == ShareStatus.PENDING_APPROVAL
                    || status == ShareStatus.ACTIVE) {
                ShareSessionSupport.revokeAndCancelPending(s, contributions, effectiveReason, now);
                count++;
                if (s.doctor != null && !s.doctor.isBlank() && notifiedDoctors.add(s.doctor)) {
                    push.notifyUser(s.doctor, "SHARE_REVOKED", "Quyền xem hồ sơ đã bị thu hồi",
                            "Bệnh nhân đã thu hồi toàn bộ phiên chia sẻ đang mở.", s.id);
                }
            }
        }
        audit.append(a.getName(), "SHARE_REVOKE_ALL", count + " sessions");
        return Map.of("status", ShareStatus.REVOKED.name(), "revokedCount", count);
    }

    @PostMapping("/shares/{id}/extension-request")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional
    public Map<String, Object> requestExtension(Authentication a, @PathVariable String id,
            @Valid @RequestBody ExtensionInput input) {
        Instant now = Instant.now();
        ShareSession s = ShareSessionSupport.requireActiveDoctorShare(shares, a.getName(), id, now);
        if (!ShareSessionSupport.ALLOWED_EXTENSION_MINUTES.contains(input.minutes())) {
            throw new IllegalArgumentException("Thời gian xin gia hạn chỉ hỗ trợ 15 hoặc 30 phút.");
        }
        s.extensionRequestedMinutes = input.minutes();
        s.extensionRequestedAt = now;
        audit.append(a.getName(), s.owner, "SHARE_EXTENSION_REQUESTED", id + " (+" + input.minutes() + "m)");
        Account doctor = accounts.findByEmailIgnoreCase(a.getName()).orElse(null);
        String doctorLabel = doctor == null ? a.getName() : doctor.fullName;
        push.notifyUser(s.owner, "SHARE_EXTENSION_REQUEST", "Yêu cầu gia hạn phiên chia sẻ",
                "Bác sĩ " + doctorLabel + " xin gia hạn thêm " + input.minutes() + " phút xem hồ sơ.", s.id);
        return shareView(s, s.owner, now);
    }

    @PostMapping("/shares/{id}/extension/approve")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, Object> approveExtension(Authentication a, @PathVariable String id) {
        ShareSession s = ownedShare(a.getName(), id);
        Instant now = Instant.now();
        if (s.extensionRequestedMinutes == null || !s.approved || s.revoked || s.status == ShareStatus.DENIED
                || (s.maxViews != null && s.viewCount >= s.maxViews)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Không có yêu cầu gia hạn hợp lệ.");
        }
        Instant base = s.expiresAt.isAfter(now) ? s.expiresAt : now;
        s.expiresAt = base.plusSeconds(s.extensionRequestedMinutes * 60L);
        s.status = ShareStatus.ACTIVE;
        int addedMinutes = s.extensionRequestedMinutes;
        s.extensionRequestedMinutes = null;
        s.extensionRequestedAt = null;
        audit.append(a.getName(), "SHARE_EXTENSION_APPROVED", id + " (+" + addedMinutes + "m)");
        push.notifyUser(s.doctor, "SHARE_EXTENSION_APPROVED", "Phiên chia sẻ đã được gia hạn",
                "Bệnh nhân đã đồng ý gia hạn thêm " + addedMinutes + " phút.", s.id);
        return shareView(s, a.getName(), now);
    }

    @PostMapping("/shares/{id}/extension/deny")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    public Map<String, Object> denyExtension(Authentication a, @PathVariable String id) {
        ShareSession s = ownedShare(a.getName(), id);
        Instant now = Instant.now();
        if (s.extensionRequestedMinutes == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Không có yêu cầu gia hạn đang chờ.");
        }
        s.extensionRequestedMinutes = null;
        s.extensionRequestedAt = null;
        audit.append(a.getName(), "SHARE_EXTENSION_DENIED", id);
        push.notifyUser(s.doctor, "SHARE_EXTENSION_DENIED", "Yêu cầu gia hạn bị từ chối",
                "Bệnh nhân không đồng ý gia hạn phiên chia sẻ.", s.id);
        return shareView(s, a.getName(), now);
    }

    @GetMapping("/shares")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional(readOnly = true)
    public List<Map<String, Object>> patientShares(Authentication a) {
        Instant now = Instant.now();
        return shares.findByOwnerOrderByCreatedAtDesc(a.getName()).stream()
                .map(s -> shareView(s, a.getName(), now)).toList();
    }

    @GetMapping("/shares/doctor")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional(readOnly = true)
    public List<Map<String, Object>> doctorShares(Authentication a,
            @RequestParam(value = "includeHistory", defaultValue = "false") boolean includeHistory) {
        Instant now = Instant.now();
        return shares.findByDoctorOrderByCreatedAtDesc(a.getName()).stream()
                .filter(s -> includeHistory || s.effectiveStatus(now) == ShareStatus.ACTIVE)
                .map(s -> shareView(s, s.owner, now)).toList();
    }

    @GetMapping("/shares/{id}/status")
    @PreAuthorize("hasAnyRole('PATIENT','DOCTOR')")
    @Transactional(readOnly = true)
    public Map<String, Object> shareStatus(Authentication a, @PathVariable String id) {
        ShareSession s = shares.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!s.owner.equals(a.getName()) && !Objects.equals(s.doctor, a.getName())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return shareView(s, s.owner, Instant.now());
    }

    @GetMapping("/shares/{id}/records")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional
    public List<Map<String, Object>> readShared(Authentication a, @PathVariable String id, HttpServletRequest request) {
        Instant now = Instant.now();
        ShareSession s = ShareSessionSupport.requireActiveDoctorShare(shares, a.getName(), id, now);
        List<String> scope = ShareSessionSupport.readScopes(s, crypto, json);
        ShareSessionSupport.ShareFilter filter = ShareSessionSupport.readFilter(s, crypto, json);
        List<Map<String, Object>> allRecords = new ArrayList<>(
                records.findByOwnerOrderByCreatedAtDesc(s.owner).stream().map(this::recordView).toList());
        allRecords.addAll(contributions.findByOwnerOrderByCreatedAtDesc(s.owner).stream()
                .filter(c -> "APPROVED".equals(c.status)).map(this::contributionRecordView).toList());
        List<Map<String, Object>> filtered = allRecords.stream()
                .filter(r -> ShareSessionSupport.isRecordAllowed(
                        scope, filter,
                        Objects.toString(r.get("id"), null),
                        Objects.toString(r.get("type"), null),
                        Objects.toString(r.get("date"), null),
                        r.get("createdAt") instanceof Instant inst ? inst : null,
                        now))
                .toList();
        s.viewCount++;
        ShareSessionSupport.recordAccess(s, filtered.size(), now);
        audit.append(a.getName(), s.owner, "SHARED_RECORDS_READ", id,
                deviceIdentity.labelForAudit(a.getName(), request));
        return filtered;
    }

    @GetMapping("/shares/{id}/bundle")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional
    public Map<String, Object> sharedBundle(Authentication a, @PathVariable String id, HttpServletRequest request) {
        Instant now = Instant.now();
        ShareSession s = ShareSessionSupport.requireActiveDoctorShare(shares, a.getName(), id, now);
        List<String> scope = ShareSessionSupport.readScopes(s, crypto, json);
        ShareSessionSupport.ShareFilter filter = ShareSessionSupport.readFilter(s, crypto, json);

        Map<String, Object> profileData = null;
        if (scope.contains("Hồ sơ tóm tắt") && profiles != null) {
            profileData = profiles.findById(s.owner).map(p -> {
                try {
                    Map<String, Object> m = new LinkedHashMap<>(
                            json.readValue(crypto.decrypt(p.encryptedPayload), new TypeReference<>() {
                            }));
                    m.put("updatedAt", p.updatedAt);
                    m.put("exists", true);
                    return m;
                } catch (Exception e) {
                    throw new IllegalStateException("Could not read encrypted profile.", e);
                }
            }).orElse(null);
        }

        List<Map<String, Object>> allRecords = new ArrayList<>(
                records.findByOwnerOrderByCreatedAtDesc(s.owner).stream().map(this::recordView).toList());
        allRecords.addAll(contributions.findByOwnerOrderByCreatedAtDesc(s.owner).stream()
                .filter(c -> "APPROVED".equals(c.status)).map(this::contributionRecordView).toList());
        List<Map<String, Object>> sharedRecords = allRecords.stream()
                .filter(r -> ShareSessionSupport.isRecordAllowed(
                        scope, filter,
                        Objects.toString(r.get("id"), null),
                        Objects.toString(r.get("type"), null),
                        Objects.toString(r.get("date"), null),
                        r.get("createdAt") instanceof Instant inst ? inst : null,
                        now))
                .toList();

        List<Map<String, Object>> sharedDocs = documents == null ? List.of()
                : documents.findByOwnerOrderByCreatedAtDesc(s.owner).stream()
                        .filter(d -> ShareSessionSupport.isDocumentAllowed(scope, filter, d, now))
                        .map(d -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("id", d.id);
                            m.put("title", d.title);
                            m.put("type", d.type);
                            m.put("contentType", d.contentType);
                            m.put("fileName", d.fileName);
                            m.put("visitDate", d.visitDate);
                            m.put("facilityName", d.facilityName);
                            m.put("diagnosis", d.diagnosis);
                            m.put("createdAt", d.createdAt);
                            return m;
                        }).toList();

        s.viewCount++;
        ShareSessionSupport.recordAccess(s, sharedRecords.size() + sharedDocs.size() + (profileData != null ? 1 : 0),
                now);
        audit.append(a.getName(), s.owner, "SHARED_RECORDS_READ", id,
                deviceIdentity.labelForAudit(a.getName(), request));
        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("share", shareView(s, s.owner, now));
        bundle.put("profile", profileData);
        bundle.put("records", sharedRecords);
        bundle.put("documents", sharedDocs);
        return bundle;
    }

    @GetMapping("/activity")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional(readOnly = true)
    public List<Map<String, Object>> patientActivity(Authentication a) {
        return audit.listForOwner(a.getName());
    }

    @GetMapping("/admin/audit")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> verifyAudit() {
        return audit.verify();
    }

    @GetMapping("/admin/audit/events")
    @PreAuthorize("hasRole('ADMIN')")
    public List<Map<String, Object>> auditEvents() {
        return audit.list();
    }

    private ShareSession ownedShare(String owner, String id) {
        ShareSession s = shares.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!s.owner.equals(owner))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return s;
    }

    private Map<String, Object> qrResponsePayload(ShareSession s, String token, List<String> scopes,
            ShareSessionSupport.ShareFilter filter, HttpServletRequest request) {
        String shareUrl = shareLinkUrl(token, request);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", s.id);
        result.put("token", token);
        result.put("shareUrl", shareUrl);
        result.put("qrDataUrl", qrDataUrl(shareUrl));
        result.put("scopes", scopes);
        result.put("allowDoctorNotes", Boolean.TRUE.equals(s.allowDoctorNotes));
        result.put("durationMinutes", s.durationMinutes);
        result.put("qrTtlMinutes", s.qrTtlMinutes);
        result.put("maxViews", s.maxViews);
        result.put("lookbackMonths", filter.lookbackMonths());
        result.put("selectedCount", filter.selectedRecordIds().size() + filter.selectedDocumentIds().size());
        result.put("expiresAt", s.expiresAt);
        result.put("qrExpiresAt", s.qrExpiresAt);
        result.put("status", ShareStatus.AWAITING_SCAN.name());
        return result;
    }

    private String shareLinkUrl(String token, HttpServletRequest request) {
        String base = publicOrigin;
        if (request != null) {
            try {
                base = ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
            } catch (Exception ignored) {
            }
        }
        return base.replaceAll("/+$", "") + "/s#" + token;
    }

    private Map<String, Object> shareView(ShareSession s, String owner, Instant now) {
        List<String> scopes = ShareSessionSupport.readScopes(s, crypto, json);
        ShareSessionSupport.ShareFilter filter = ShareSessionSupport.readFilter(s, crypto, json);
        ShareStatus effective = s.effectiveStatus(now);
        Account doctor = s.doctor == null ? null : accounts.findByEmailIgnoreCase(s.doctor).orElse(null);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", s.id);
        result.put("owner", owner);
        result.put("doctor", Objects.toString(s.doctor, ""));
        result.put("doctorName", doctor == null ? "" : doctor.fullName);
        result.put("doctorFacility", doctor == null ? "" : Objects.toString(doctor.facilityName, ""));
        result.put("scopes", scopes);
        result.put("allowDoctorNotes", Boolean.TRUE.equals(s.allowDoctorNotes));
        result.put("status", effective.name());
        result.put("requested", s.requested);
        result.put("approved", s.approved);
        result.put("revoked", effective == ShareStatus.REVOKED);
        result.put("qrExpired", s.qrExpiresAt != null && !s.qrExpiresAt.isAfter(now));
        result.put("createdAt", s.createdAt);
        result.put("qrExpiresAt", s.qrExpiresAt);
        result.put("scannedAt", s.scannedAt);
        result.put("approvalExpiresAt", s.approvalExpiresAt);
        result.put("approvedAt", s.approvedAt);
        result.put("deniedAt", s.deniedAt);
        result.put("revokedAt", s.revokedAt);
        result.put("expiresAt", s.expiresAt);
        result.put("decisionReason", s.decisionReason);
        if (effective == ShareStatus.PENDING_APPROVAL && s.verificationCode != null) {
            result.put("verificationCode", s.verificationCode);
        }
        result.put("durationMinutes", s.durationMinutes);
        result.put("qrTtlMinutes", s.qrTtlMinutes);
        result.put("maxViews", s.maxViews);
        result.put("viewCount", s.viewCount);
        result.put("accessedItemCount", s.accessedItemCount);
        result.put("lastAccessedAt", s.lastAccessedAt);
        result.put("lookbackMonths", filter.lookbackMonths());
        result.put("selectedCount", filter.selectedRecordIds().size() + filter.selectedDocumentIds().size());
        result.put("extensionRequestedMinutes", s.extensionRequestedMinutes);
        result.put("extensionRequestedAt", s.extensionRequestedAt);
        return result;
    }

    private Map<String, Object> recordView(HealthRecord r) {
        try {
            Map<String, Object> m = json.readValue(crypto.decrypt(r.encryptedPayload), new TypeReference<>() {
            });
            m.put("id", r.id);
            m.put("createdAt", r.createdAt);
            m.put("version", r.version);
            m.put("editable", true);
            return m;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> contributionRecordView(DoctorContribution contribution) {
        try {
            Map<String, Object> payload = json.readValue(crypto.decrypt(contribution.encryptedPayload),
                    new TypeReference<>() {
                    });
            Account doc = accounts.findByEmailIgnoreCase(contribution.doctor).orElse(null);
            String docLabel = doc != null && doc.fullName != null && !doc.fullName.isBlank()
                    ? doc.fullName
                            + (doc.facilityName != null && !doc.facilityName.isBlank() ? " · " + doc.facilityName : "")
                    : contribution.doctor;
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", contribution.id);
            result.put("title", payload.get("title"));
            result.put("type", "PRESCRIPTION".equals(payload.get("type")) ? "Đơn thuốc" : "Ghi chú");
            result.put("date", contribution.createdAt.toString());
            result.put("place", "Bác sĩ " + docLabel);
            result.put("content", payload.get("content"));
            result.put("createdAt", contribution.createdAt);
            result.put("editable", false);
            return result;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String encrypt(Object value) {
        try {
            return crypto.encrypt(json.writeValueAsString(value));
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }

    private String qrDataUrl(String qrContent) {
        try {
            var hints = Map.<EncodeHintType, Object>of(EncodeHintType.MARGIN, 2);
            var matrix = new QRCodeWriter().encode(qrContent, BarcodeFormat.QR_CODE, 360, 360, hints);
            BufferedImage image = MatrixToImageWriter.toBufferedImage(matrix);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "PNG", out);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception e) {
            throw new IllegalStateException("Could not render share QR", e);
        }
    }

    private static String cleanReason(ReasonInput input) {
        if (input == null || input.reason() == null || input.reason().isBlank())
            return null;
        String trimmed = input.reason().trim();
        if (trimmed.length() > 500)
            throw new IllegalArgumentException("Lý do tối đa 500 ký tự.");
        return trimmed;
    }

    public record RecordInput(@NotBlank @jakarta.validation.constraints.Size(max = 160) String title,
            @NotBlank @jakarta.validation.constraints.Size(max = 40) String type,
            @jakarta.validation.constraints.Size(max = 40) String date,
            @jakarta.validation.constraints.Size(max = 160) String place,
            @jakarta.validation.constraints.Size(max = 2000) String diagnosis) {
    }

    public record RecordUpdateInput(@NotBlank @jakarta.validation.constraints.Size(max = 160) String title,
            @NotBlank @jakarta.validation.constraints.Size(max = 40) String type,
            @NotBlank @jakarta.validation.constraints.Size(max = 40) String date,
            @NotBlank @jakarta.validation.constraints.Size(max = 160) String place,
            @jakarta.validation.constraints.Size(max = 2000) String diagnosis,
            @NotNull Long version) {
    }

    public record MedicationItemInput(
            @NotBlank @jakarta.validation.constraints.Size(max = 120) String name,
            @jakarta.validation.constraints.Size(max = 120) String activeIngredient,
            @NotBlank @jakarta.validation.constraints.Size(max = 80) String strength,
            @NotBlank @jakarta.validation.constraints.Size(max = 40) String form,
            @NotNull @Positive @Digits(integer = 6, fraction = 3) BigDecimal doseAmount,
            @NotBlank @jakarta.validation.constraints.Size(max = 40) String doseUnit,
            @Min(1) @Max(6) int timesPerDay,
            @Min(1) @Max(365) int durationDays,
            @jakarta.validation.constraints.Size(max = 500) String instructions) {
    }

    public record PrescriptionInput(
            @NotBlank @jakarta.validation.constraints.Size(max = 160) String title,
            @NotBlank String date,
            @NotBlank @jakarta.validation.constraints.Size(max = 160) String place,
            @jakarta.validation.constraints.Size(max = 2000) String diagnosis,
            @NotBlank @jakarta.validation.constraints.Size(max = 120) String prescriber,
            @NotEmpty List<@Valid MedicationItemInput> medications) {
    }

    public record LabResultInput(
            @NotBlank @jakarta.validation.constraints.Size(max = 160) String title,
            @NotBlank String sampleDate,
            @NotBlank @jakarta.validation.constraints.Size(max = 160) String facilityName,
            @NotBlank @jakarta.validation.constraints.Size(max = 120) String testName,
            @NotNull @Digits(integer = 10, fraction = 4) BigDecimal value,
            @NotBlank @jakarta.validation.constraints.Size(max = 40) String unit,
            @Digits(integer = 10, fraction = 4) BigDecimal referenceLow,
            @Digits(integer = 10, fraction = 4) BigDecimal referenceHigh) {
    }

    public record ShareInput(@NotEmpty List<@NotBlank String> scopes, int durationMinutes, Boolean allowDoctorNotes,
            Integer qrTtlMinutes, Integer maxViews, Integer lookbackMonths,
            List<String> selectedRecordIds, List<String> selectedDocumentIds) {
        public ShareInput {
            if (!List.of(15, 30, 120, 1440).contains(durationMinutes))
                throw new IllegalArgumentException("Thời hạn không hợp lệ");
        }
    }

    public record ScanInput(@NotBlank String token) {
    }

    public record ReasonInput(@jakarta.validation.constraints.Size(max = 500) String reason) {
    }

    public record ExtensionInput(int minutes) {
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> invalid(IllegalArgumentException e) {
        return Map.of("error", Objects.toString(e.getMessage(), "Dữ liệu không hợp lệ"));
    }
}
