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
import org.springframework.beans.factory.annotation.Autowired;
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
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;

@RestController
@RequestMapping("/api")
class HealthFeaturesController {
    private static final int MAX_DOCUMENT_BYTES = 5 * 1024 * 1024;
    private static final Set<String> DOCUMENT_TYPES = Set.of("Đơn thuốc", "Xét nghiệm", "Lần khám", "Tài liệu");

    private final PatientProfileRepository profiles;
    private final HealthDocumentRepository documents;
    private final HealthReminderRepository reminders;
    private final DoseLogRepository doseLogs;
    private final HealthAppointmentRepository appointments;
    private final DoctorContributionRepository contributions;
    private final ShareSessionRepository shares;
    private final CryptoService crypto;
    private final AuditService audit;
    private final DeviceIdentityService deviceIdentity;
    private final ObjectMapper json;

    @Autowired
    HealthFeaturesController(PatientProfileRepository profiles, HealthDocumentRepository documents,
            HealthReminderRepository reminders, DoctorContributionRepository contributions,
            ShareSessionRepository shares, CryptoService crypto, AuditService audit,
            ObjectMapper json, DeviceIdentityService deviceIdentity, DoseLogRepository doseLogs,
            HealthAppointmentRepository appointments) {
        this.profiles = profiles;
        this.documents = documents;
        this.reminders = reminders;
        this.contributions = contributions;
        this.shares = shares;
        this.crypto = crypto;
        this.audit = audit;
        this.json = json;
        this.deviceIdentity = deviceIdentity;
        this.doseLogs = doseLogs;
        this.appointments = appointments;
    }

    HealthFeaturesController(PatientProfileRepository profiles, HealthDocumentRepository documents,
            HealthReminderRepository reminders, DoctorContributionRepository contributions,
            ShareSessionRepository shares, CryptoService crypto, AuditService audit,
            ObjectMapper json, DeviceIdentityService deviceIdentity) {
        this(profiles, documents, reminders, contributions, shares, crypto, audit, json, deviceIdentity, null, null);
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

    @GetMapping("/documents/{id}/content")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    ResponseEntity<byte[]> patientDocumentContent(Authentication authentication, @PathVariable String id) {
        HealthDocument document = documents.findByIdAndOwner(id, authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        byte[] content = Base64.getDecoder().decode(crypto.decrypt(document.encryptedContent));
        audit.append(authentication.getName(), "DOCUMENT_READ", id);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + document.fileName + "\"")
                .contentType(MediaType.parseMediaType(document.contentType))
                .body(content);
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
            String contentType = validDocumentType(content, file.getContentType());
            if (contentType == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Chỉ chấp nhận JPEG, PNG hoặc PDF hợp lệ, tối đa 5 MB.");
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
    Map<String, Object> sharedProfile(Authentication authentication, @PathVariable String shareId,
            HttpServletRequest request) {
        Instant now = Instant.now();
        ShareSession share = ShareSessionSupport.requireActiveDoctorShare(shares, authentication.getName(), shareId,
                now);
        if (!scopes(share).contains("Hồ sơ tóm tắt")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Phiên này không được cấp quyền xem hồ sơ tóm tắt.");
        }
        PatientProfile profile = profiles.findById(share.owner)
                .orElseThrow(
                        () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bệnh nhân chưa tạo hồ sơ tóm tắt."));
        ShareSessionSupport.recordAccess(share, 1, now);
        audit.append(authentication.getName(), share.owner, "SHARED_PROFILE_READ", shareId,
                deviceIdentity.labelForAudit(authentication.getName(), request));
        return profileView(profile, true);
    }

    @GetMapping("/shares/{shareId}/documents")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional
    List<Map<String, Object>> sharedDocuments(Authentication authentication, @PathVariable String shareId,
            HttpServletRequest request) {
        Instant now = Instant.now();
        ShareSession share = ShareSessionSupport.requireActiveDoctorShare(shares, authentication.getName(), shareId,
                now);
        List<String> scope = scopes(share);
        ShareSessionSupport.ShareFilter filter = ShareSessionSupport.readFilter(share, crypto, json);
        List<Map<String, Object>> visible = documents.findByOwnerOrderByCreatedAtDesc(share.owner).stream()
                .filter(document -> ShareSessionSupport.isDocumentAllowed(scope, filter, document, now))
                .map(this::documentView).toList();
        ShareSessionSupport.recordAccess(share, visible.size(), now);
        audit.append(authentication.getName(), share.owner, "SHARED_DOCUMENTS_LIST", shareId,
                deviceIdentity.labelForAudit(authentication.getName(), request));
        return visible;
    }

    @GetMapping("/shares/{shareId}/documents/{documentId}/content")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional
    ResponseEntity<byte[]> sharedDocumentContent(Authentication authentication, @PathVariable String shareId,
            @PathVariable String documentId, HttpServletRequest request) {
        Instant now = Instant.now();
        ShareSession share = ShareSessionSupport.requireActiveDoctorShare(shares, authentication.getName(), shareId,
                now);
        HealthDocument document = documents.findByIdAndOwner(documentId, share.owner)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!ShareSessionSupport.isDocumentAllowed(scopes(share),
                ShareSessionSupport.readFilter(share, crypto, json), document, now)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Tài liệu không thuộc phạm vi chia sẻ.");
        }
        byte[] content = Base64.getDecoder().decode(crypto.decrypt(document.encryptedContent));
        ShareSessionSupport.recordAccess(share, 1, now);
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
        ZoneId zone = parseZone(input.timeZone());
        List<String> times = normalizeTimes(input.times(), input.dueAt(), zone);
        List<Integer> days = normalizeDays(input.daysOfWeek(), input.repeatDaily());
        LocalDate startDate = parseScheduleDate(input.startDate(), input.dueAt().atZone(zone).toLocalDate());
        LocalDate endDate = input.endDate() == null || input.endDate().isBlank()
                ? null
                : parseScheduleDate(input.endDate(), null);
        if (endDate != null && endDate.isBefore(startDate)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ngày kết thúc phải sau ngày bắt đầu.");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", input.type());
        payload.put("title", input.title().trim());
        payload.put("details", input.details() == null ? "" : input.details().trim());
        payload.put("times", times);
        payload.put("daysOfWeek", days);
        payload.put("startDate", startDate.toString());
        payload.put("endDate", endDate == null ? "" : endDate.toString());
        payload.put("timeZone", zone.getId());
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

    @GetMapping("/dose-logs")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    List<Map<String, Object>> listDoseLogs(Authentication authentication,
            @RequestParam(required = false) LocalDate date) {
        LocalDate requestedDate = date == null ? LocalDate.now() : date;
        Instant now = Instant.now();
        List<Map<String, Object>> result = new ArrayList<>();
        for (HealthReminder reminder : reminders.findByOwnerOrderByDueAtAsc(authentication.getName())) {
            Map<String, Object> payload = readReminderPayload(reminder);
            if (!"MEDICATION".equals(payload.get("type"))) {
                continue;
            }
            ReminderSchedule schedule = reminderSchedule(reminder, payload);
            if (requestedDate.isBefore(schedule.startDate())
                    || (schedule.endDate() != null && requestedDate.isAfter(schedule.endDate()))
                    || (!reminder.repeatDaily && !requestedDate.equals(schedule.startDate()))
                    || (!schedule.daysOfWeek().isEmpty()
                            && !schedule.daysOfWeek().contains(requestedDate.getDayOfWeek().getValue()))) {
                continue;
            }
            for (LocalTime time : schedule.times()) {
                Instant scheduledAt = requestedDate.atTime(time).atZone(schedule.zone())
                        .toInstant().truncatedTo(ChronoUnit.SECONDS);
                DoseLog log = doseLogs.findByOwnerAndReminderIdAndScheduledAt(
                        authentication.getName(), reminder.id, scheduledAt)
                        .orElseGet(() -> doseLogs.save(new DoseLog(
                                UUID.randomUUID().toString(), authentication.getName(), reminder.id, scheduledAt, now)));
                if (log.status == DoseLogStatus.PENDING && !now.isBefore(scheduledAt.plusSeconds(3600))
                        || log.status == DoseLogStatus.SNOOZED && log.snoozedUntil != null
                                && !now.isBefore(log.snoozedUntil.plusSeconds(3600))) {
                    log.status = DoseLogStatus.MISSED;
                    log.updatedAt = now;
                }
                result.add(doseLogView(log, payload));
            }
        }
        result.sort(Comparator.comparing(row -> (Instant) row.get("scheduledAt")));
        return result;
    }

    @PostMapping("/dose-logs/{id}/taken")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, Object> markDoseTaken(Authentication authentication, @PathVariable String id) {
        DoseLog log = ownedDoseLog(authentication.getName(), id);
        if (log.status == DoseLogStatus.SKIPPED || log.status == DoseLogStatus.TAKEN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Liều này đã được ghi nhận.");
        }
        log.status = DoseLogStatus.TAKEN;
        log.snoozedUntil = null;
        log.updatedAt = Instant.now();
        audit.append(authentication.getName(), "DOSE_LOG_TAKEN", log.id);
        return doseLogView(log, reminderPayloadFor(authentication.getName(), log.reminderId));
    }

    @PostMapping("/dose-logs/{id}/skip")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, Object> skipDose(Authentication authentication, @PathVariable String id) {
        DoseLog log = ownedDoseLog(authentication.getName(), id);
        if (log.status == DoseLogStatus.SKIPPED || log.status == DoseLogStatus.TAKEN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Liều này đã được ghi nhận.");
        }
        log.status = DoseLogStatus.SKIPPED;
        log.snoozedUntil = null;
        log.updatedAt = Instant.now();
        audit.append(authentication.getName(), "DOSE_LOG_SKIPPED", log.id);
        return doseLogView(log, reminderPayloadFor(authentication.getName(), log.reminderId));
    }

    @PostMapping("/dose-logs/{id}/snooze")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, Object> snoozeDose(Authentication authentication, @PathVariable String id,
            @Valid @RequestBody SnoozeInput input) {
        DoseLog log = ownedDoseLog(authentication.getName(), id);
        if (log.status != DoseLogStatus.PENDING && log.status != DoseLogStatus.SNOOZED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Chỉ có thể hoãn liều đang chờ.");
        }
        if (!Set.of(5, 10, 15, 30).contains(input.minutes()) || log.snoozeCount >= 3) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Chỉ được hoãn 5/10/15/30 phút, tối đa 3 lần.");
        }
        log.status = DoseLogStatus.SNOOZED;
        log.snoozeCount++;
        log.snoozedUntil = Instant.now().plusSeconds(input.minutes() * 60L);
        log.updatedAt = Instant.now();
        audit.append(authentication.getName(), "DOSE_LOG_SNOOZED", log.id + " +" + input.minutes() + "m");
        return doseLogView(log, reminderPayloadFor(authentication.getName(), log.reminderId));
    }

    @GetMapping("/appointments")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional(readOnly = true)
    List<Map<String, Object>> listAppointments(Authentication authentication) {
        return appointments.findByOwnerOrderByStartsAtAsc(authentication.getName()).stream()
                .map(this::appointmentView).toList();
    }

    @PostMapping("/appointments")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, Object> createAppointment(Authentication authentication, @Valid @RequestBody AppointmentInput input) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", input.title().trim());
        payload.put("facilityName", input.facilityName().trim());
        payload.put("doctorName", input.doctorName() == null ? "" : input.doctorName().trim());
        payload.put("department", input.department() == null ? "" : input.department().trim());
        payload.put("purpose", input.purpose() == null ? "" : input.purpose().trim());
        payload.put("preparation", input.preparation() == null ? "" : input.preparation().trim());
        Instant now = Instant.now();
        HealthAppointment appointment = new HealthAppointment(
                UUID.randomUUID().toString(), authentication.getName(), encrypt(payload), input.startsAt(), now);
        appointments.save(appointment);
        audit.append(authentication.getName(), "APPOINTMENT_CREATED", appointment.id);
        return appointmentView(appointment);
    }

    @PutMapping("/appointments/{id}/status")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, Object> updateAppointmentStatus(Authentication authentication, @PathVariable String id,
            @Valid @RequestBody AppointmentStatusInput input) {
        HealthAppointment appointment = appointments.findByIdAndOwner(id, authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!Set.of("BOOKED", "ATTENDED", "CANCELLED").contains(input.status())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Trạng thái lịch hẹn không hợp lệ.");
        }
        appointment.status = input.status();
        audit.append(authentication.getName(), "APPOINTMENT_STATUS_UPDATED", id + ":" + input.status());
        return appointmentView(appointment);
    }

    @DeleteMapping("/appointments/{id}")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional
    Map<String, String> deleteAppointment(Authentication authentication, @PathVariable String id) {
        HealthAppointment appointment = appointments.findByIdAndOwner(id, authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        appointments.delete(appointment);
        audit.append(authentication.getName(), "APPOINTMENT_DELETED", id);
        return Map.of("status", "deleted");
    }

    @GetMapping("/contributions")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional(readOnly = true)
    List<Map<String, Object>> patientContributions(Authentication authentication) {
        return contributions.findByOwnerOrderByCreatedAtDesc(authentication.getName()).stream()
                .map(this::contributionView).toList();
    }

    @GetMapping("/contributions/doctor")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional(readOnly = true)
    List<Map<String, Object>> doctorContributions(Authentication authentication) {
        return contributions.findByDoctorOrderByCreatedAtDesc(authentication.getName()).stream()
                .map(this::contributionView).toList();
    }

    @GetMapping("/dose-logs/adherence")
    @PreAuthorize("hasRole('PATIENT')")
    @Transactional(readOnly = true)
    Map<String, Object> doseAdherence(Authentication authentication,
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(required = false) String zone) {
        if (doseLogs == null) {
            throw new ResponseStatusException(HttpStatus.NOT_IMPLEMENTED, "Nhật ký liều chưa sẵn sàng.");
        }
        int window = Math.min(Math.max(days, 1), 30);
        ZoneId zoneId;
        try {
            zoneId = zone == null || zone.isBlank() ? ZoneId.systemDefault() : ZoneId.of(zone);
        } catch (java.time.DateTimeException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Múi giờ không hợp lệ.");
        }
        LocalDate today = LocalDate.now(zoneId);
        Instant start = today.minusDays(window - 1L).atStartOfDay(zoneId).toInstant();
        Instant end = today.plusDays(1).atStartOfDay(zoneId).toInstant().minusMillis(1);
        Map<LocalDate, Map<DoseLogStatus, Integer>> counts = new LinkedHashMap<>();
        for (int offset = window - 1; offset >= 0; offset--) {
            counts.put(today.minusDays(offset), new EnumMap<>(DoseLogStatus.class));
        }
        for (DoseLog log : doseLogs.findByOwnerAndScheduledAtBetweenOrderByScheduledAtAsc(
                authentication.getName(), start, end)) {
            LocalDate day = log.scheduledAt.atZone(zoneId).toLocalDate();
            Map<DoseLogStatus, Integer> dayCounts = counts.get(day);
            if (dayCounts != null) {
                dayCounts.merge(log.status, 1, Integer::sum);
            }
        }
        int taken = 0;
        int skipped = 0;
        int missed = 0;
        int pending = 0;
        int snoozed = 0;
        List<Map<String, Object>> byDay = new ArrayList<>();
        for (Map.Entry<LocalDate, Map<DoseLogStatus, Integer>> entry : counts.entrySet()) {
            int dayTaken = entry.getValue().getOrDefault(DoseLogStatus.TAKEN, 0);
            int daySkipped = entry.getValue().getOrDefault(DoseLogStatus.SKIPPED, 0);
            int dayMissed = entry.getValue().getOrDefault(DoseLogStatus.MISSED, 0);
            int dayPending = entry.getValue().getOrDefault(DoseLogStatus.PENDING, 0);
            int daySnoozed = entry.getValue().getOrDefault(DoseLogStatus.SNOOZED, 0);
            taken += dayTaken;
            skipped += daySkipped;
            missed += dayMissed;
            pending += dayPending;
            snoozed += daySnoozed;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", entry.getKey().toString());
            row.put("taken", dayTaken);
            row.put("skipped", daySkipped);
            row.put("missed", dayMissed);
            row.put("pending", dayPending);
            row.put("snoozed", daySnoozed);
            byDay.add(row);
        }
        int decided = taken + skipped + missed;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("days", window);
        result.put("taken", taken);
        result.put("skipped", skipped);
        result.put("missed", missed);
        result.put("pending", pending);
        result.put("snoozed", snoozed);
        result.put("adherencePercent", decided == 0 ? null : (int) Math.round(taken * 100.0 / decided));
        result.put("byDay", byDay);
        return result;
    }

    @PostMapping("/shares/{shareId}/contributions")
    @PreAuthorize("hasRole('DOCTOR')")
    @Transactional
    Map<String, Object> createContribution(Authentication authentication, @PathVariable String shareId,
            @Valid @RequestBody ContributionInput input) {
        Instant now = Instant.now();
        ShareSession share = ShareSessionSupport.requireActiveDoctorShare(shares, authentication.getName(), shareId,
                now);
        if (!Boolean.TRUE.equals(share.allowDoctorNotes)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Bệnh nhân chưa cho phép gửi ghi chú hoặc đơn thuốc.");
        }
        if (!Set.of("NOTE", "PRESCRIPTION").contains(input.type())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Loại ghi chú không hợp lệ.");
        }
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

    private DoseLog ownedDoseLog(String owner, String id) {
        return doseLogs.findByIdAndOwner(id, owner)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private Map<String, Object> reminderPayloadFor(String owner, String reminderId) {
        return reminders.findByIdAndOwner(reminderId, owner)
                .map(this::readReminderPayload)
                .orElseGet(() -> Map.of("title", "Lời nhắc đã xóa"));
    }

    private Map<String, Object> readReminderPayload(HealthReminder reminder) {
        try {
            return json.readValue(crypto.decrypt(reminder.encryptedPayload), new TypeReference<>() {
            });
        } catch (Exception error) {
            throw new IllegalStateException("Could not read the encrypted reminder.", error);
        }
    }

    private ReminderSchedule reminderSchedule(HealthReminder reminder, Map<String, Object> payload) {
        ZoneId zone;
        try {
            zone = ZoneId.of(Objects.toString(payload.get("timeZone"), ZoneId.systemDefault().getId()));
        } catch (java.time.DateTimeException error) {
            throw new IllegalStateException("The saved reminder time zone is invalid.", error);
        }
        List<String> timeValues = json.convertValue(payload.get("times"), new TypeReference<>() {
        });
        List<LocalTime> times = timeValues == null || timeValues.isEmpty()
                ? List.of(reminder.dueAt.atZone(zone).toLocalTime())
                : timeValues.stream().map(LocalTime::parse).toList();
        List<Integer> days = json.convertValue(payload.get("daysOfWeek"), new TypeReference<>() {
        });
        String rawStart = Objects.toString(payload.get("startDate"), "");
        LocalDate start = rawStart.isBlank() ? reminder.dueAt.atZone(zone).toLocalDate() : LocalDate.parse(rawStart);
        String rawEnd = Objects.toString(payload.get("endDate"), "");
        LocalDate end = rawEnd.isBlank() ? null : LocalDate.parse(rawEnd);
        return new ReminderSchedule(zone, times, days == null ? List.of() : days, start, end);
    }

    private static ZoneId parseZone(String value) {
        try {
            return value == null || value.isBlank() ? ZoneId.systemDefault() : ZoneId.of(value);
        } catch (java.time.DateTimeException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Múi giờ không hợp lệ.");
        }
    }

    private static List<String> normalizeTimes(List<String> supplied, Instant dueAt, ZoneId zone) {
        if (supplied == null || supplied.isEmpty()) {
            return List.of(LocalTime.ofInstant(dueAt, zone).truncatedTo(ChronoUnit.MINUTES).toString());
        }
        if (supplied.size() > 6) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Chỉ hỗ trợ tối đa 6 giờ uống thuốc mỗi ngày.");
        }
        List<String> normalized = new ArrayList<>();
        for (String value : supplied) {
            try {
                if (value == null || value.isBlank()) {
                    throw new java.time.DateTimeException("Missing time");
                }
                String time = LocalTime.parse(value).truncatedTo(ChronoUnit.MINUTES).toString();
                if (normalized.contains(time)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Không được lặp giờ uống thuốc.");
                }
                normalized.add(time);
            } catch (java.time.DateTimeException error) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Giờ uống thuốc cần theo định dạng HH:mm.");
            }
        }
        return normalized;
    }

    private static List<Integer> normalizeDays(List<Integer> supplied, boolean repeatDaily) {
        if (supplied == null || supplied.isEmpty()) {
            return List.of();
        }
        if (!repeatDaily || supplied.size() > 7 || supplied.stream().anyMatch(day -> day == null || day < 1 || day > 7)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ngày lặp cần từ thứ Hai đến Chủ nhật.");
        }
        return supplied.stream().distinct().sorted().toList();
    }

    private static LocalDate parseScheduleDate(String value, LocalDate fallback) {
        if (value == null || value.isBlank()) {
            if (fallback == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ngày bắt đầu không hợp lệ.");
            }
            return fallback;
        }
        try {
            return LocalDate.parse(value);
        } catch (java.time.DateTimeException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ngày cần theo định dạng YYYY-MM-DD.");
        }
    }

    private Map<String, Object> doseLogView(DoseLog log, Map<String, Object> reminderPayload) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", log.id);
        result.put("reminderId", log.reminderId);
        result.put("title", Objects.toString(reminderPayload.get("title"), "Lời nhắc đã xóa"));
        result.put("scheduledAt", log.scheduledAt);
        result.put("status", log.status.name());
        result.put("snoozeCount", log.snoozeCount);
        result.put("snoozedUntil", log.snoozedUntil);
        result.put("updatedAt", log.updatedAt);
        return result;
    }

    private Map<String, Object> appointmentView(HealthAppointment appointment) {
        try {
            Map<String, Object> result = new LinkedHashMap<>(json.readValue(
                    crypto.decrypt(appointment.encryptedPayload), new TypeReference<>() {
                    }));
            result.put("id", appointment.id);
            result.put("startsAt", appointment.startsAt);
            result.put("status", appointment.status);
            result.put("createdAt", appointment.createdAt);
            return result;
        } catch (Exception error) {
            throw new IllegalStateException("Could not read the encrypted appointment.", error);
        }
    }

    private record ReminderSchedule(ZoneId zone, List<LocalTime> times, List<Integer> daysOfWeek,
            LocalDate startDate, LocalDate endDate) {
    }

    private List<String> scopes(ShareSession share) {
        return ShareSessionSupport.readScopes(share, crypto, json);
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
            result.putAll(json.readValue(crypto.decrypt(profile.encryptedPayload), new TypeReference<>() {
            }));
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
        Map<String, Object> result = new LinkedHashMap<>(readReminderPayload(reminder));
        result.put("id", reminder.id);
        result.put("dueAt", reminder.dueAt);
        result.put("repeatDaily", reminder.repeatDaily);
        return result;
    }

    private Map<String, Object> contributionView(DoctorContribution contribution) {
        try {
            Map<String, Object> result = new LinkedHashMap<>(json.readValue(
                    crypto.decrypt(contribution.encryptedPayload), new TypeReference<>() {
                    }));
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

    private static String validDocumentType(byte[] bytes, String contentType) {
        String image = validImageType(bytes, contentType);
        if (image != null) {
            return image;
        }
        boolean pdf = bytes.length >= 5 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F'
                && bytes[4] == '-';
        if (pdf && ("application/pdf".equals(contentType) || "application/octet-stream".equals(contentType))) {
            return "application/pdf";
        }
        return null;
    }

    private static String validImageType(byte[] bytes, String contentType) {
        if ("image/jpeg".equals(contentType) && bytes.length >= 3
                && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff) {
            return "image/jpeg";
        }
        byte[] png = { (byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10 };
        if ("image/png".equals(contentType) && bytes.length >= png.length
                && Arrays.equals(Arrays.copyOf(bytes, png.length), png)) {
            return "image/png";
        }
        return null;
    }

    private static String safeFilename(String original) {
        if (original == null || original.isBlank())
            return "health-document";
        String base = original.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "_");
        return base.substring(0, Math.min(base.length(), 120));
    }

    record ProfileInput(@Size(max = 120) String bloodType, @Size(max = 2000) String allergies,
            @Size(max = 2000) String chronicConditions, @Size(max = 2000) String currentMedications,
            @Size(max = 120) String emergencyContactName, @Size(max = 40) String emergencyContactPhone) {
    }

    record ReminderInput(@NotBlank @Size(max = 20) String type, @NotBlank @Size(max = 160) String title,
            @Size(max = 1000) String details, @NotNull Instant dueAt, boolean repeatDaily,
            List<String> times, List<Integer> daysOfWeek, String startDate, String endDate, String timeZone) {
        ReminderInput(String type, String title, String details, Instant dueAt, boolean repeatDaily) {
            this(type, title, details, dueAt, repeatDaily, null, null, null, null, null);
        }
    }

    record SnoozeInput(int minutes) {
    }

    record AppointmentInput(@NotBlank @Size(max = 160) String title, @NotNull Instant startsAt,
            @NotBlank @Size(max = 160) String facilityName, @Size(max = 120) String doctorName,
            @Size(max = 120) String department, @Size(max = 1000) String purpose,
            @Size(max = 1000) String preparation) {
    }

    record AppointmentStatusInput(@NotBlank @Size(max = 16) String status) {
    }

    record ContributionInput(@NotBlank @Size(max = 20) String type, @NotBlank @Size(max = 160) String title,
            @NotBlank @Size(max = 4000) String content) {
    }
}
